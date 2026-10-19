package dev.mcrepl.universal.fixture;

/** Value-returning target and handlers used by the richer post-load Mixin fixture. */
public final class RicherMixinTarget {
    public int value(int input) {
        if (input < 0) return -input;
        return input + 2;
    }

    public int replaced(int input) {
        return input - 1000;
    }

    public static long staticValue(long input) {
        return input * 2L;
    }

    public static int staticOwner(RicherMixinTarget target, int input) {
        return input;
    }

    public static int replace(RicherMixinTarget self, int input) {
        return input + 100;
    }

    public static int modify(int original, RicherMixinTarget self, int input) {
        return original * 3;
    }

    public static long modifyStatic(long original, long input) {
        return original + 5L;
    }

    public static int touches;

    public static void touch(int input) {
        if (input < 0) return;
        touches += 10;
    }

    public static void beforeTouch(int input) {
        touches += input;
    }

    public static void afterTouch(int input) {
        touches += 100 * input;
    }

    public int preferred(int input) {
        return input;
    }

    public static int preferred(RicherMixinTarget target, int input) {
        return -input;
    }
}
