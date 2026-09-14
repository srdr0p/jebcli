package com.cxv.jebcli;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

public final class JebCli {
    private static final String CONFIG_FILE_NAME = "jebcli.properties";
    private static final String CONFIG_JEB_HOME = "jeb.home";

    public static void main(String[] args) {
        int exitCode = new JebCli().run(args);
        if(exitCode != 0) {
            System.exit(exitCode);
        }
    }

    private int run(String[] args) {
        try {
            Mode mode = detectMode(args);
            if(mode == Mode.HELP) {
                printUsage();
                return args.length == 0 ? 2 : 0;
            }

            Path selfJar = locateSelfJar();
            if(mode == Mode.CONFIG) {
                try(URLClassLoader loader = new URLClassLoader(new URL[] {selfJar.toUri().toURL()},
                        ClassLoader.getPlatformClassLoader())) {
                    return invokeMain(loader, "com.cxv.jebcli.ConfigCli", args);
                }
            }

            Path cwd = Path.of("").toAbsolutePath().normalize();
            Path configPath = resolveConfigPath(args, cwd);
            Path jebHome = resolveJebHome(args, configPath, cwd, selfJar);
            Path jebJar = jebHome.resolve("bin").resolve("app").resolve("jeb.jar");
            if(!Files.isRegularFile(jebJar)) {
                System.err.println("Validation failed: JEB home not found. Use --jeb-home, set JEB_HOME, set config key jeb.home, or run from a JEB directory; expected bin/app/jeb.jar or app/jeb.jar.");
                return 10;
            }

            try(URLClassLoader loader = new URLClassLoader(
                    new URL[] {selfJar.toUri().toURL(), jebJar.toUri().toURL()},
                    ClassLoader.getPlatformClassLoader())) {
                return invokeMain(loader, "com.cxv.jebcli.ApkDecompileCli", withResolvedJebHome(args, jebHome));
            }
        }
        catch(Exception e) {
            System.err.println("Unexpected startup failure: " + e.getMessage());
            return 30;
        }
    }

    private static int invokeMain(ClassLoader loader, String className, String[] args) throws Exception {
        Class<?> mainClass = Class.forName(className, true, loader);
        Method mainMethod = mainClass.getMethod("main", String[].class);
        try {
            mainMethod.invoke(null, (Object)args);
            return 0;
        }
        catch(InvocationTargetException e) {
            Throwable cause = e.getCause();
            if(cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if(cause instanceof Error error) {
                throw error;
            }
            throw new Exception(cause.getMessage(), cause);
        }
    }

    private static Path locateSelfJar() throws Exception {
        CodeSource codeSource = JebCli.class.getProtectionDomain().getCodeSource();
        if(codeSource == null || codeSource.getLocation() == null) {
            throw new Exception("Could not locate jebcli.jar");
        }
        return Paths.get(codeSource.getLocation().toURI()).toAbsolutePath().normalize();
    }

    private static Path resolveConfigPath(String[] args, Path cwd) {
        for(int i = 0; i < args.length; i++) {
            if("--config".equals(args[i]) && i + 1 < args.length) {
                Path configPath = Path.of(args[i + 1]);
                return configPath.isAbsolute() ? configPath.normalize() : cwd.resolve(configPath).normalize();
            }
        }
        return cwd.resolve(CONFIG_FILE_NAME);
    }

    private static Path resolveJebHome(String[] args, Path configPath, Path cwd, Path selfJar) {
        List<Path> candidates = new ArrayList<>();
        for(int i = 0; i < args.length; i++) {
            if("--jeb-home".equals(args[i]) && i + 1 < args.length) {
                candidates.add(resolveAgainst(cwd, Path.of(args[i + 1])));
            }
        }

        String env = System.getenv("JEB_HOME");
        if(env != null && !env.isBlank()) {
            candidates.add(Path.of(env));
        }

        String configured = loadConfigQuietly(configPath).getProperty(CONFIG_JEB_HOME);
        if(configured != null && !configured.isBlank()) {
            candidates.add(Path.of(configured));
        }

        Path jarDir = selfJar.getParent();
        if(jarDir != null) {
            candidates.add(jarDir);
            Path jarParent = jarDir.getParent();
            if(jarParent != null) {
                candidates.add(jarParent);
            }
        }

        candidates.add(cwd);
        for(Path candidate: candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            Path resolvedHome = normalizeJebHomeCandidate(normalized);
            if(resolvedHome != null) {
                return resolvedHome;
            }
        }
        return cwd;
    }

    private static String[] withResolvedJebHome(String[] args, Path jebHome) {
        for(int i = 0; i < args.length; i++) {
            if("--jeb-home".equals(args[i])) {
                return args;
            }
        }

        String[] delegated = new String[args.length + 2];
        delegated[0] = "--jeb-home";
        delegated[1] = jebHome.toString();
        System.arraycopy(args, 0, delegated, 2, args.length);
        return delegated;
    }

    private static Path normalizeJebHomeCandidate(Path candidate) {
        if(Files.isRegularFile(candidate.resolve("bin").resolve("app").resolve("jeb.jar"))) {
            return candidate;
        }
        if(Files.isRegularFile(candidate.resolve("app").resolve("jeb.jar"))) {
            Path parent = candidate.getParent();
            return parent == null ? candidate : parent;
        }
        return null;
    }

    private static Properties loadConfigQuietly(Path configPath) {
        Properties config = new Properties();
        if(configPath == null || !Files.isRegularFile(configPath)) {
            return config;
        }
        try(InputStream in = Files.newInputStream(configPath)) {
            config.load(in);
        }
        catch(Exception ignored) {
        }
        return config;
    }

    private static Path resolveAgainst(Path baseDir, Path path) {
        if(path == null || path.isAbsolute()) {
            return path;
        }
        return baseDir.resolve(path).normalize();
    }

    private static Mode detectMode(String[] args) {
        if(args.length == 0) {
            return Mode.HELP;
        }
        List<String> positionals = new ArrayList<>();
        for(int i = 0; i < args.length; i++) {
            String arg = args[i];
            if("-h".equals(arg) || "--help".equals(arg)) {
                return Mode.HELP;
            }
            if(expectsValue(arg)) {
                i++;
                continue;
            }
            if(arg.startsWith("-")) {
                continue;
            }
            positionals.add(arg);
        }
        if(!positionals.isEmpty() && "config".equals(positionals.get(0))) {
            return Mode.CONFIG;
        }
        return Mode.DECOMPILE;
    }

    private static boolean expectsValue(String arg) {
        return "--apk".equals(arg)
                || "--out".equals(arg)
                || "--jeb-home".equals(arg)
                || "--cwd".equals(arg)
                || "--config".equals(arg)
                || "--class".equals(arg);
    }

    private static void printUsage() {
        System.out.println("""
                Usage:
                  java -jar dist\\jebcli.jar --apk <file.apk> --out <output-dir> [--jeb-home <path>]
                  java -jar dist\\jebcli.jar <file.apk> <output-dir> [--jeb-home <path>]
                  java -jar dist\\jebcli.jar config get jeb.home
                  java -jar dist\\jebcli.jar config set jeb.home <path>
                  java -jar dist\\jebcli.jar config unset jeb.home
                  java -jar dist\\jebcli.jar config list

                Options:
                  --apk <path>       APK file to analyze and decompile
                  --out <path>       Output directory
                  --jeb-home <path>  JEB installation directory containing bin/app/jeb.jar or a bin directory containing app/jeb.jar
                  --config <path>    Config file path; default is jebcli.properties in the caller directory
                  --class <glob>     Decompile only classes matching the glob; repeatable
                  --verbose          Print all exporter progress logs without throttling
                  -h, --help         Show this help
                """);
    }

    private enum Mode {
        HELP,
        CONFIG,
        DECOMPILE
    }
}
