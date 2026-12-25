package dev.sulfurframe.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Optional;

/**
 * A left click in the open screen for the agent bridge's `sf click` ("click=&lt;x&gt;:&lt;y&gt;,done=&lt;file&gt;"; x and y
 * are pixels of an `sf shot` picture). It goes in where GLFW's button callback does, the game's own mouse handler
 * (Yarn Mouse.onMouseButton, Mojang MouseHandler.onPress), not at Screen.mouseClicked: Fabric's screen mouse events
 * and mixins on the handler see it, as with a real click. The real pointer does not move, so a covered window is fine.
 * The handler's position stays at the clicked point from the press until a moment after the release: screens that read
 * it every frame (Dear ImGui) would otherwise see the pointer leave with the button down, a drag instead of a click.
 *
 * Not seen by code that asks GLFW for the button state itself. Never clicks into the world: no open screen, no click.
 * Answer file: "done" and what happened, or the reason it was not done. Fabric 1.21.1's handler; Java 8, reflection.
 */
final class GameClick {
    private GameClick() {}

    private static final int LEFT = 0, PRESS = 1, RELEASE = 0;
    /** Between press and release, so the game draws and ticks with the button down, as in a quick real click. */
    private static final long HOLD_MS = 80;

    // 0 client, 1 mouse handler field, 2 button callback, 3 x, 4 y, 5 screen field, 6 window handle,
    // 7 + 8 window size (pointer units), 9 + 10 framebuffer size (screenshot pixels), 11 + 12 GUI size, 13 widget at
    private static final String[][] NAMES = {
            {"net.minecraft.client.MinecraftClient", "mouse", "onMouseButton", "x", "y", "currentScreen", "getHandle",
                    "getWidth", "getHeight", "getFramebufferWidth", "getFramebufferHeight", "getScaledWidth", "getScaledHeight", "hoveredElement"},
            {"net.minecraft.client.Minecraft", "mouseHandler", "onPress", "xpos", "ypos", "screen", "getWindow",
                    "getScreenWidth", "getScreenHeight", "getWidth", "getHeight", "getGuiScaledWidth", "getGuiScaledHeight", "getChildAt"},
    };

    static void click(Instrumentation inst, final String at, final String doneFile) {
        try {
            String[] xy = at.split(":");
            final int px = Integer.parseInt(xy[0]), py = Integer.parseInt(xy[1]);
            for (Class<?> c : inst.getAllLoadedClasses()) for (final String[] n : NAMES) {
                if (!c.getName().equals(n[0])) continue;
                final Object mc = c.getMethod("getInstance").invoke(null);
                final Method execute = c.getMethod("execute", Runnable.class);
                execute.invoke(mc, new Runnable() {
                    public void run() {
                        try { press(mc, n, px, py, execute, doneFile); }
                        catch (Throwable t) { answer(doneFile, "failed: " + cause(t)); }
                    }
                });
                return;
            }
            answer(doneFile, "no named Minecraft client");
        } catch (Throwable t) {
            answer(doneFile, "failed: " + cause(t));
        }
    }

    /** On the game thread: checks, the press, and the release a moment later. */
    private static void press(final Object mc, final String[] n, final int px, final int py, final Method execute, final String doneFile) throws Exception {
        Object screen = get(mc, n[5]);
        if (screen == null) { answer(doneFile, "no screen is open (sf click works in screens, not in the world)"); return; }
        if (call(mc, "getOverlay") != null) { answer(doneFile, "the game is showing a loading screen; try again when it is gone"); return; }
        final Object window = call(mc, "getWindow"), mouse = get(mc, n[1]);
        int fbW = number(window, n[9]), fbH = number(window, n[10]);
        if (px < 0 || py < 0 || px >= fbW || py >= fbH) { answer(doneFile, px + "," + py + " is outside the picture (" + fbW + "x" + fbH + ")"); return; }
        final Method button = buttonCallback(mouse.getClass(), n[2]);
        if (button == null) { answer(doneFile, "sf click does not know this Minecraft version's mouse handler (made for 1.21.1)"); return; }
        final long handle = ((Number) call(window, n[6])).longValue();
        // the middle of the pixel, in the units GLFW reports the pointer in (they differ from pixels on a scaled display)
        final double x = (px + 0.5) * number(window, n[7]) / fbW, y = (py + 0.5) * number(window, n[8]) / fbH;
        final String before = name(screen), target = widgetAt(screen, n[13], (px + 0.5) * number(window, n[11]) / fbW, (py + 0.5) * number(window, n[12]) / fbH);
        final Field fx = field(mouse.getClass(), n[3]), fy = field(mouse.getClass(), n[4]);
        final double oldX = fx.getDouble(mouse), oldY = fy.getDouble(mouse);
        final Throwable pressError = send(mouse, fx, fy, button, handle, PRESS, x, y);
        // not from here with execute(): it would run in the same frame
        Thread t = new Thread("sf-click-release") {
            public void run() {
                try {
                    Thread.sleep(HOLD_MS);
                    execute.invoke(mc, new Runnable() {
                        public void run() {
                            try {
                                Throwable error = send(mouse, fx, fy, button, handle, RELEASE, x, y);
                                if (pressError != null) error = pressError;
                                Object now = get(mc, n[5]);
                                String what = px + "," + py + " on " + target + "; screen: " + before + " -> " + (now == null ? "none" : name(now));
                                SfHooks.log("click for the agent: " + what);
                                if (error == null) answer(doneFile, "done", "clicked " + what);
                                else answer(doneFile, "clicked " + what + ", but its code threw " + cause(error) + " (stack trace in the game's output)");
                            } catch (Throwable t) { answer(doneFile, "failed at the release: " + cause(t)); }
                        }
                    });
                } catch (Throwable t) { answer(doneFile, "failed at the release: " + cause(t)); }
                finally { putBack(mc, execute, mouse, fx, fy, x, y, oldX, oldY); }
            }
        };
        t.setDaemon(true);
        t.start();
    }

    /** The handler's own position again, once a frame has seen the release. Not if something moved it since (the real pointer, a grab): that is newer. */
    private static void putBack(Object mc, Method execute, final Object mouse, final Field fx, final Field fy,
                                final double x, final double y, final double oldX, final double oldY) {
        try {
            Thread.sleep(HOLD_MS);
            execute.invoke(mc, new Runnable() {
                public void run() {
                    try {
                        if (fx.getDouble(mouse) != x || fy.getDouble(mouse) != y) return;
                        fx.setDouble(mouse, oldX);
                        fy.setDouble(mouse, oldY);
                    } catch (IllegalAccessException ignored) { }
                }
            });
        } catch (Exception ignored) { }
    }

    /** One button event at (x, y), which stays the handler's position. Returns what the game's code threw, or null. */
    private static Throwable send(Object mouse, Field fx, Field fy, Method button, long handle, int action, double x, double y) throws Exception {
        fx.setDouble(mouse, x);
        fy.setDouble(mouse, y);
        try {
            button.invoke(mouse, handle, LEFT, action, 0);
            return null;
        } catch (InvocationTargetException e) {   // a real click would have crashed the game here; the agent gets the reason instead
            Throwable t = e.getCause() == null ? e : e.getCause();
            t.printStackTrace();
            return t;
        }
    }

    /** (window, button, action, modifiers); newer versions pass an input object instead: null. */
    private static Method buttonCallback(Class<?> mouse, String name) {
        for (Method m : mouse.getDeclaredMethods())
            if (m.getName().equals(name) && Arrays.equals(m.getParameterTypes(), new Class<?>[]{long.class, int.class, int.class, int.class})) {
                m.setAccessible(true);
                return m;
            }
        return null;
    }

    /** The screen's widget there, so a click beside the button shows in the answer. Screens that draw their own have none. */
    private static String widgetAt(Object screen, String method, double x, double y) {
        try {
            Object found = screen.getClass().getMethod(method, double.class, double.class).invoke(screen, x, y);
            if (!(found instanceof Optional) || !((Optional<?>) found).isPresent()) return "no widget";
            Object w = ((Optional<?>) found).get();
            String text = "";
            try { text = String.valueOf(call(call(w, "getMessage"), "getString")).replace('\n', ' '); } catch (Exception ignored) { }
            return name(w) + (text.isEmpty() ? "" : " \"" + text + "\"");
        } catch (Throwable t) {
            return "an unknown widget";
        }
    }

    private static String name(Object o) {   // not getSimpleName: empty for anonymous classes
        String n = o.getClass().getName();
        return n.substring(n.lastIndexOf('.') + 1);
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass())
            try { Field f = k.getDeclaredField(name); f.setAccessible(true); return f; } catch (NoSuchFieldException ignored) { }
        throw new NoSuchFieldException(c.getName() + "." + name);
    }

    private static Object get(Object o, String name) throws Exception { return field(o.getClass(), name).get(o); }

    private static Object call(Object o, String name) throws Exception {
        Method m = o.getClass().getMethod(name);
        m.setAccessible(true);
        return m.invoke(o);
    }

    private static int number(Object o, String name) throws Exception { return ((Number) call(o, name)).intValue(); }

    private static String cause(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return String.valueOf(t).replace('\n', ' ');
    }

    private static void answer(String file, String... lines) {
        if (file == null) return;
        try {
            Path f = Paths.get(file), tmp = f.resolveSibling(f.getFileName() + ".part");
            Files.write(tmp, Arrays.asList(lines), StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignored) { }
    }
}
