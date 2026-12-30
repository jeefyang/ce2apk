package com.ce2apk.pc;

import java.io.File;

public final class EngineCli {
    public static void main(String[] args) {
        PatcherEngine.Listener listener = new PatcherEngine.Listener() {
            public void log(String line) { System.out.println(line); }
            public void progress(int percent, String step) { log(percent + "% " + step); }
        };
        if (args.length == 2 && args[0].equals("inspect")) {
            PatcherEngine.Inspect r = PatcherEngine.inspect(new File(args[1]), listener);
            if (r.ok) return;
            System.err.println(r.code + " " + r.message);
        } else if (args.length == 3 && args[0].equals("patch")) {
            PatcherEngine.Result r = PatcherEngine.patch(new File(args[1]), new File(args[2]), listener);
            System.out.println(r.message);
            if (r.ok) return;
        } else System.err.println("EngineCli inspect <apk> | patch <in> <out>");
        System.exit(1);
    }
}
