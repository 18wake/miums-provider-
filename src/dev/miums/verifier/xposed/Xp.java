package dev.miums.verifier.xposed;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

/**
 * Lightweight libxposed API 101/102 helper for MiUmsVerifier.
 * Always loads classes with initialize=false to avoid premature <clinit> crashes.
 */
public final class Xp {

    public static final String TAG = "MiUmsVerifier.Xp";

    private static volatile XposedInterface sXp;
    private static volatile ClassLoader sAppCl;

    private Xp() {
    }

    public static void init(XposedInterface xp, ClassLoader appCl) {
        sXp = xp;
        if (appCl != null) {
            sAppCl = appCl;
        }
    }

    public static void setAppClassLoader(ClassLoader cl) {
        if (cl != null) {
            sAppCl = cl;
        }
    }

    public static XposedInterface getInterface() {
        return sXp;
    }

    public static ClassLoader getAppClassLoader() {
        return sAppCl;
    }

    public static void log(String msg) {
        Log.i(TAG, msg);
        XposedInterface xp = sXp;
        if (xp != null) {
            try {
                xp.log(Log.INFO, TAG, msg);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void warn(String msg, Throwable tr) {
        Log.w(TAG, msg, tr);
        XposedInterface xp = sXp;
        if (xp != null) {
            try {
                xp.log(Log.WARN, TAG, msg, tr);
            } catch (Throwable ignored) {
            }
        }
    }

    public static Class<?> findClass(String name) throws ClassNotFoundException {
        ClassLoader cl = sAppCl;
        if (cl == null) {
            cl = Xp.class.getClassLoader();
        }
        return Class.forName(name, false, cl);
    }

    public static abstract class MethodHook implements XposedInterface.Hooker {
        public static final Object PROCEED = new Object();

        protected Object before(XposedInterface.Chain chain) throws Throwable {
            return PROCEED;
        }

        protected Object after(XposedInterface.Chain chain, Object result) throws Throwable {
            return result;
        }

        @Override
        public final Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object b = before(chain);
            if (b != PROCEED) {
                return b;
            }
            Object r = chain.proceed();
            return after(chain, r);
        }
    }

    public static boolean hookExecutable(Executable target, MethodHook hook) {
        XposedInterface xp = sXp;
        if (xp == null || target == null) {
            return false;
        }
        try {
            target.setAccessible(true);
            xp.hook(target).intercept(hook);
            return true;
        } catch (Throwable t) {
            warn("hook failed: " + target, t);
            return false;
        }
    }

    public static boolean hookMethod(Class<?> cls, String name, Class<?>[] params, MethodHook hook) {
        try {
            Method m = findMethodExact(cls, name, params);
            return hookExecutable(m, hook);
        } catch (Throwable t) {
            warn("hookMethod failed: " + (cls == null ? "null" : cls.getName()) + "#" + name, t);
            return false;
        }
    }

    public static int hookAllConstructors(Class<?> cls, MethodHook hook) {
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            if (hookExecutable(c, hook)) {
                n++;
            }
        }
        return n;
    }

    public static Method findMethodExact(Class<?> c, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(c.getName() + "#" + name);
    }
}
