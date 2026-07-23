package dev.mcrepl.universal.fixture;

/** Invocation and field-operation target used by the exact redirect fixture. */
public final class RedirectMixinTarget {
    private int value = 3;
    private static long staticValue = 4L;

    private int helper(int input) {
        return input + 1;
    }

    private static long staticHelper(long input) {
        return input * 2L;
    }

    private static int staticOwnerHelper(RedirectMixinTarget target, int input) {
        return input;
    }

    public int invokeInstance(int input) {
        return helper(input) + helper(input + 1);
    }

    public long invokeStatic(long input) {
        return staticHelper(input);
    }

    public int invokeStaticOwner(int input) {
        return staticOwnerHelper(this, input);
    }

    public int getInstance() {
        return value;
    }

    public void setInstance(int input) {
        value = input;
    }

    public static long getStatic() {
        return staticValue;
    }

    public static void setStatic(long input) {
        staticValue = input;
    }

    public int rawInstance() {
        return value;
    }

    public static long rawStatic() {
        return staticValue;
    }

    public static int redirectInstance(
        RedirectMixinTarget self,
        int input) {
        return input * 10;
    }

    public static long redirectStatic(long input) {
        return input + 100L;
    }

    public static int redirectStaticOwner(RedirectMixinTarget target, int input) {
        return input + 200;
    }

    public static int redirectGet(RedirectMixinTarget self) {
        return 77;
    }

    public static void redirectSet(RedirectMixinTarget self, int input) {
        self.value = input + 5;
    }

    public static long redirectStaticGet() {
        return 88L;
    }

    public static void redirectStaticSet(long input) {
        staticValue = input + 7L;
    }
}
