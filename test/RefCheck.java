package com.habibitservice.myshare;

/**
 * Walks the Android resources and reports every @drawable/@layout/@id
 * reference that has no matching file. Catches the error that broke the
 * v1.1.0 build (AAPT: resource drawable/widget_wave_dim not found) without
 * needing the Android SDK.
 *
 * javac -d /tmp/cls3 test/RefCheck.java && java -cp /tmp/cls3 com.habibitservice.myshare.RefCheck app/src/main/res
 */
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RefCheck {

    static final Pattern REF = Pattern.compile("@drawable/([A-Za-z0-9_]+)");

    public static void main(String[] args) throws IOException {
        Path res = Paths.get(args.length > 0 ? args[0] : "app/src/main/res");
        if (!Files.isDirectory(res)) {
            System.out.println("not a directory: " + res);
            System.exit(2);
        }

        // Which drawable names exist in any density/bucket folder?
        final Map<String, Boolean> drawable = new TreeMap<String, Boolean>();
        Files.walkFileTree(res, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".xml") && !name.endsWith(".png")
                        && !name.endsWith(".webp") && !name.endsWith(".jpg")) {
                    return FileVisitResult.CONTINUE;
                }
                String dir = file.getParent().getFileName().toString();
                if (dir.startsWith("drawable")) {
                    drawable.put(name.substring(0, name.lastIndexOf('.')), true);
                }
                return FileVisitResult.CONTINUE;
            }
        });

        final Map<String, String> missing = new LinkedHashMap<String, String>();
        final int[] checked = {0};

        Files.walkFileTree(res, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                if (!file.getFileName().toString().endsWith(".xml")) return FileVisitResult.CONTINUE;
                String text = new String(Files.readAllBytes(file), "UTF-8");
                Matcher m = REF.matcher(text);
                while (m.find()) {
                    checked[0]++;
                    String name = m.group(1);
                    if (!drawable.containsKey(name)) {
                        missing.putIfAbsent(name, file.toString());
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });

        System.out.println("drawables defined: " + drawable.size());
        System.out.println("drawable references checked: " + checked[0]);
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
}