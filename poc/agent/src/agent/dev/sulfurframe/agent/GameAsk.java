package dev.sulfurframe.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * Asks the player in the game's chat before SulfurFrame breaks into what they are doing ("ask=&lt;question file&gt;",
 * the disruption rules): a line with clickable answers, and a hint above the hotbar so it is seen without opening the
 * chat. A click runs "/sfanswer &lt;id&gt; &lt;key&gt;", a client command (Fabric's client command API, so nothing
 * goes to the server), which writes the key to "&lt;question file&gt;.answer" for the IDE or sf run to read.
 *
 * Question file, UTF-8: line 1 the id, line 2 the question, then one "key\tlabel\thover" line per answer.
 *
 * Fabric dev clients with Fabric API's client commands (Yarn or Mojang names). Elsewhere it writes "unavailable" to
 * the answer file at once and the IDE asks in its own notification only. Java 8, reflection only.
 */
final class GameAsk {
    private GameAsk() {}

    /** Question id -> its answer file. Kept across attaches (this class stays loaded). */
    private static final Map<String, Path> OPEN = Collections.synchronizedMap(new HashMap<String, Path>());

    // 0 client, 1 HUD field, 2 chat getter, 3 add message, 4 text class, 5 literal, 6 style class, 7 empty style field,
    // 8 click event class, 9 click action enum, 10 hover event class, 11 hover action enum, 12 formatting class,
    // 13 hud overlay setter, 14 with color
    private static final String[][] NAMES = {
            {"net.minecraft.client.MinecraftClient", "inGameHud", "getChatHud", "addMessage", "net.minecraft.text.Text", "literal",
                    "net.minecraft.text.Style", "EMPTY", "net.minecraft.text.ClickEvent", "net.minecraft.text.ClickEvent$Action",
                    "net.minecraft.text.HoverEvent", "net.minecraft.text.HoverEvent$Action", "net.minecraft.util.Formatting", "setOverlayMessage", "withColor"},
            {"net.minecraft.client.Minecraft", "gui", "getChat", "addMessage", "net.minecraft.network.chat.Component", "literal",
                    "net.minecraft.network.chat.Style", "EMPTY", "net.minecraft.network.chat.ClickEvent", "net.minecraft.network.chat.ClickEvent$Action",
                    "net.minecraft.network.chat.HoverEvent", "net.minecraft.network.chat.HoverEvent$Action", "net.minecraft.ChatFormatting", "setOverlayMessage", "withColor"},
    };

    static void ask(Instrumentation inst, final String questionFile) {
        final Path qf = Paths.get(questionFile);
        final Path answer = Paths.get(questionFile + ".answer");
        try {
            List<String> lines = Files.readAllLines(qf, StandardCharsets.UTF_8);
            final String id = lines.get(0).trim(), question = lines.get(1);
            final List<String[]> choices = new ArrayList<String[]>();
            for (String l : lines.subList(2, lines.size())) if (!l.trim().isEmpty()) choices.add(l.split("\t", -1));
            String[] n = null;
            Class<?> mc = null;
            for (String[] names : NAMES) { mc = loaded(inst, names[0]); if (mc != null) { n = names; break; } }
            if (mc == null) { write(answer, "unavailable no named Minecraft client"); return; }
            final ClassLoader l = mc.getClassLoader();
            final Class<?> internals;
            try { internals = Class.forName("net.fabricmc.fabric.impl.command.client.ClientCommandInternals", true, l); }
            catch (ClassNotFoundException e) { write(answer, "unavailable no Fabric client commands"); return; }
            final Object client = mc.getMethod("getInstance").invoke(null);
            final String[] names = n;
            final Class<?> mcClass = mc;
            OPEN.put(id, answer);
            mc.getMethod("execute", Runnable.class).invoke(client, new Runnable() {
                public void run() {
                    try {
                        Object dispatcher = internals.getMethod("getActiveDispatcher").invoke(null);
                        if (dispatcher == null) { write(answer, "unavailable not in a world"); return; }
                        registerCommand(l, dispatcher);
                        show(l, mcClass, client, names, id, question, choices);
                        SfHooks.log("asked in chat: " + question);
                    } catch (Throwable t) {
                        SfHooks.log("asking in chat failed: " + t);
                        try { write(answer, "unavailable " + t); } catch (Exception ignored) { }
                    }
                }
            });
        } catch (Throwable t) {
            SfHooks.log("asking in chat failed: " + t);
            try { write(answer, "unavailable " + t); } catch (Exception ignored) { }
        }
    }

    /**
     * Run a client command as a click on a chat answer does ("clientcmd=&lt;base64&gt;", self-tests): through Fabric's
     * client command dispatcher on the client thread.
     */
    static void clientCommand(Instrumentation inst, final String command) {
        try {
            Class<?> mc = null;
            for (String[] names : NAMES) { mc = loaded(inst, names[0]); if (mc != null) break; }
            if (mc == null) return;
            final Class<?> internals = Class.forName("net.fabricmc.fabric.impl.command.client.ClientCommandInternals", true, mc.getClassLoader());
            Object client = mc.getMethod("getInstance").invoke(null);
            mc.getMethod("execute", Runnable.class).invoke(client, new Runnable() {
                public void run() {
                    try {
                        Object ran = internals.getMethod("executeCommand", String.class).invoke(null, command);
                        SfHooks.log("client command /" + command + ": " + ran);
                    } catch (Throwable t) { SfHooks.log("client command failed: " + t); }
                }
            });
        } catch (Throwable t) {
            SfHooks.log("client command unavailable: " + t);
        }
    }

    /** "/sfanswer <id> <key>" on the client's command dispatcher (it is made again at every world join). */
    private static void registerCommand(ClassLoader l, Object dispatcher) throws Exception {
        Class<?> dispatcherClass = Class.forName("com.mojang.brigadier.CommandDispatcher", false, l);
        Object root = dispatcherClass.getMethod("getRoot").invoke(dispatcher);
        if (root.getClass().getMethod("getChild", String.class).invoke(root, "sfanswer") != null) return;
        Class<?> literalB = Class.forName("com.mojang.brigadier.builder.LiteralArgumentBuilder", false, l);
        Class<?> requiredB = Class.forName("com.mojang.brigadier.builder.RequiredArgumentBuilder", false, l);
        Class<?> argBuilder = Class.forName("com.mojang.brigadier.builder.ArgumentBuilder", false, l);
        Class<?> stringArg = Class.forName("com.mojang.brigadier.arguments.StringArgumentType", false, l);
        Class<?> argType = Class.forName("com.mojang.brigadier.arguments.ArgumentType", false, l);
        final Class<?> commandIf = Class.forName("com.mojang.brigadier.Command", false, l);
        final Class<?> contextClass = Class.forName("com.mojang.brigadier.context.CommandContext", false, l);
        final Method getString = stringArg.getMethod("getString", contextClass, String.class);
        Object command = Proxy.newProxyInstance(l, new Class<?>[]{commandIf}, new InvocationHandler() {
            public Object invoke(Object proxy, Method m, Object[] a) throws Throwable {
                if (m.getName().equals("run")) {
                    String words = (String) getString.invoke(null, a[0], "answer");
                    answered(words);
                    return 1;
                }
                if (m.getName().equals("hashCode")) return System.identityHashCode(proxy);
                if (m.getName().equals("equals")) return proxy == a[0];
                if (m.getName().equals("toString")) return "SulfurFrame /sfanswer";
                return null;
            }
        });
        Object arg = requiredB.getMethod("argument", String.class, argType).invoke(null, "answer", stringArg.getMethod("greedyString").invoke(null));
        argBuilder.getMethod("executes", commandIf).invoke(arg, command);
        Object lit = literalB.getMethod("literal", String.class).invoke(null, "sfanswer");
        argBuilder.getMethod("then", argBuilder).invoke(lit, arg);
        dispatcherClass.getMethod("register", literalB).invoke(dispatcher, lit);
    }

    /** "<id> <key>" from a click: the key goes to that question's answer file; a second click on it is ignored. */
    private static void answered(String words) {
        String[] w = words.trim().split("\\s+", 2);
        if (w.length < 2) return;
        Path f = OPEN.remove(w[0]);
        if (f == null) { SfHooks.log("chat answer for a question already answered: " + words); return; }
        try { write(f, w[1].trim()); SfHooks.log("chat answer: " + w[1].trim()); } catch (Exception e) { SfHooks.log("chat answer not written: " + e); }
    }

    /** The question line with its clickable answers, and the hint above the hotbar. On the client thread. */
    private static void show(ClassLoader l, Class<?> mc, Object client, String[] n, String id, String question, List<String[]> choices) throws Exception {
        Class<?> text = Class.forName(n[4], false, l), style = Class.forName(n[6], false, l);
        Class<?> click = Class.forName(n[8], false, l), clickAction = Class.forName(n[9], false, l);
        Class<?> hover = Class.forName(n[10], false, l), hoverAction = Class.forName(n[11], false, l);
        Class<?> fmt = Class.forName(n[12], false, l);
        Method literal = text.getMethod(n[5], String.class);
        Object line = literal.invoke(null, "[SulfurFrame] " + question + "\n");
        Object gold = enumValue(fmt, "GOLD"), green = enumValue(fmt, "GREEN"), gray = enumValue(fmt, "GRAY");
        setStyle(line, style.getField(n[7]).get(null), "withColor", fmt, gold);
        Object runCommand = enumValue(clickAction, "RUN_COMMAND");
        Object showText = hoverAction.getField("SHOW_TEXT").get(null);
        Constructor<?> clickNew = click.getConstructor(clickAction, String.class);
        Constructor<?> hoverNew = null;
        for (Constructor<?> c : hover.getConstructors()) if (c.getParameterTypes().length == 2) hoverNew = c;
        boolean first = true;
        for (String[] c : choices) {
            Object button = literal.invoke(null, (first ? "  " : "   ") + "[" + c[1] + "]");
            Object st = style.getField(n[7]).get(null);
            st = style.getMethod(n[14], fmt).invoke(st, first ? green : gray);
            st = style.getMethod("withClickEvent", click).invoke(st, clickNew.newInstance(runCommand, "/sfanswer " + id + " " + c[0]));
            if (hoverNew != null && c.length > 2 && !c[2].isEmpty()) st = style.getMethod("withHoverEvent", hover).invoke(st, hoverNew.newInstance(showText, literal.invoke(null, c[2])));
            button.getClass().getMethod("setStyle", style).invoke(button, st);
            line.getClass().getMethod("append", text).invoke(line, button);
            first = false;
        }
        Object hud = field(mc, n[1]).get(client);
        Object chat = hud.getClass().getMethod(n[2]).invoke(hud);
        chat.getClass().getMethod(n[3], text).invoke(chat, line);
        hud.getClass().getMethod(n[13], text, boolean.class).invoke(hud, literal.invoke(null, "SulfurFrame is asking: open the chat (T)"), false);
    }

    private static void setStyle(Object textObj, Object empty, String withColor, Class<?> fmt, Object color) throws Exception {
        Object st = empty.getClass().getMethod(withColor, fmt).invoke(empty, color);
        textObj.getClass().getMethod("setStyle", empty.getClass()).invoke(textObj, st);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(Class<?> e, String name) { return Enum.valueOf((Class) e, name); }

    private static void write(Path f, String s) throws Exception {
        Path tmp = Paths.get(f + ".tmp");
        Files.write(tmp, (s + "\n").getBytes(StandardCharsets.UTF_8));
        Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private static Class<?> loaded(Instrumentation inst, String name) {
        for (Class<?> c : inst.getAllLoadedClasses()) if (c.getName().equals(name)) return c;
        return null;
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try { Field f = k.getDeclaredField(name); f.setAccessible(true); return f; } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }
}
