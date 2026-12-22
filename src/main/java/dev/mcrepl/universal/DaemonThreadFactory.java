package dev.mcrepl.universal;

import java.util.concurrent.ThreadFactory;

/** Numbered daemon threads, so no mcREPL pool can keep the target JVM alive. */
final class DaemonThreadFactory implements ThreadFactory {
    private final String prefix;
    private int number;

    DaemonThreadFactory(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public synchronized Thread newThread(Runnable runnable) {
        Thread thread = new Thread(runnable, prefix + '-' + (++number));
        thread.setDaemon(true);
        return thread;
    }
}
