package com.habibitservice.myshare;

/**
 * Reports every R.<type>.<name> reference in the Kotlin sources that has
 * no matching resource, the same check the Kotlin compiler performs.
 * Added after the build failed on "Unresolved reference
 * 'ic_widget_pause_coral_png'" etc.
 *
 * javac -d /tmp/cls4 test/RSymbolCheck.java
 * java -cp /tmp/cls4 com.habibitservice.myshare.RSymbolCheck app/src/main
 */
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RSymbolCheck {

    static final Pattern REF = Pattern.compile("R\\.([a-z]+)\\.([A-Za-z0-9_]+)");

    static final Map<String, String> DIRS = new HashMap<String, String>();
    static {
        // R type -> resource directory prefix
        DIRS.put("drawable", "drawable");
        DIRS.put("layout", "layout");
        DIRS.put("mipmap", "mipmap");
        DIRS.put("anim", "anim");
        DIRS.put("menu", "menu");
        DIRS.put("xml", "xml");
        DIRS.put("raw", "raw");
        DIRS.put("font", "font");
        DIRS.put("color", "color");
        DIRS.put("values", "values");
    }

    public static void main(String[] args) throws IOException {
        Path main = Paths.get(args.length > 0 ? args[0] : "app/src/main");
        final Path res = main.resolve("res");
        final Path java = main.resolve("java");
        if (!Files.isDirectory(res) || !Files.isDirectory(java)) {
            System.out.println("expected res/ and java/ under " + main);
            System.exit(2);
        }

        // names defined in any values/*.xml (colors, strings, styles, ids)
        final Map<String, Boolean> values = new TreeMap<String, Boolean>();
        Files.walkFileTree(res.resolve("values"), new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                Matcher m = Pattern.compile("name=\"([A-Za-z0-9_\\.]+)\"")
                        .matcher(new String(Files.readAllBytes(file), "UTF-8"));
                while (m.find()) values.put(m.group(1), true);
                return FileVisitResult.CONTINUE;
            }
        });

        final Map<String, String> missing = new TreeMap<String, String>();
        final int[] checked = {0};
        Files.walkFileTree(java, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                if (!file.getFileName().toString().endsWith(".kt")) return FileVisitResult.CONTINUE;
                String text = new String(Files.readAllBytes(file), "UTF-8");
                Matcher m = REF.matcher(text);
                while (m.find()) {
                    String type = m.group(1);
                    String name = m.group(2);
                    checked[0]++;
                    if (!exists(res, values, type, name)) {
                        missing.putIfAbsent(type + "/" + name, file.getFileName().toString());
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });

        System.out.println("R references checked: " + checked[0]);
        if (missing.isEmpty()) {
            System.out.println("MISSING: none");
            return;
        }
        System.out.println("MISSING " + missing.size() + ":");
        for (Map.Entry<String, String> e : missing.entrySet()) {
            System.out.println("  " + e.getKey() + "   <- " + e.getValue());
        }
        System.exit(1);
    }

    static boolean exists(Path res, Map<String, Boolean> values, String type, String name) {
        // ids come from layouts or values
        if (type.equals("id") || type.equals("string") || type.equals("style")
                || type.equals("color") || type.equals("dimen")
                || type.equals("integer") || type.equals("bool")
                || type.equals("array") || type.equals("plurals")
                || type.equals("attr") || type.equals("theme")) {
            if (values.containsKey(name)) return true;
            if (type.equals("id")) {
                return grepName(res, name);
            }
            return false;
        }
        String prefix = DIRS.get(type);
        if (prefix == null) return true;   // unknown type: do not cry wolf
        try {
            Files.walkFileTree(res, new SimpleFileVisitor<Path>() {
                boolean[] found = {false};
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        try (java.util.stream.Stream<Path> s = Files.walk(res, 2)) {
            return s.anyMatch(p -> {
                Path parent = p.getParent();
                if (parent == null) return false;
                String dir = parent.getFileName().toString();
                if (!dir.startsWith(prefix)) return false;
                String fn = p.getFileName().toString();
                int dot = fn.lastIndexOf('.');
                return dot > 0 && fn.substring(0, dot).equals(name);
            });
        } catch (IOException e) {
            return false;
        }
    }

    static boolean grepName(Path res, String name) {
        try (java.util.stream.Stream<Path> s = Files.walk(res)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".xml")).anyMatch(p -> {
                try {
                    return new String(Files.readAllBytes(p), "UTF-8")
                            .contains("@+id/" + name);
                } catch (IOException e) {
                    return false;
                }
            });
        } catch (IOException e) {
            return false;
        }
    }
}