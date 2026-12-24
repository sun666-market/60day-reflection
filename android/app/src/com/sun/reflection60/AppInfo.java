package com.sun.reflection60;

public final class AppInfo {
    public final String pkg;
    public final String label;
    public final boolean game;
    public AppInfo(String pkg, String label) {
        this(pkg, label, false);
    }
    public AppInfo(String pkg, String label, boolean game) {
        this.pkg = pkg;
        this.label = label;
        this.game = game;
    }
}
