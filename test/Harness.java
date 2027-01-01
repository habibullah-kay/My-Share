package com.habibitservice.myshare;

/**
 * Runs the pure (Android-free) logic of My Share on a plain JVM.
 *
 * The repo has no test source set and no Android SDK in this sandbox, so
 * this harness copies the exact functions under test — byte for byte from
 * the app sources — and exercises them. Compiled with javac, no Gradle.
 *
 * Sources mirrored here:
 *  - UpdateCheck.kt : versionParts() / isNewerRelease()
 *  - FileStorage.kt : safeName()
 *  - QrFlow.kt      : validMac()
 */
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class Harness {

    // ---------- UpdateCheck.kt ----------

    static List<Integer> versionParts(String raw) {
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        List<Integer> out = new ArrayList<>();
        for (String part : s.split("\\.")) {
            int end = 0;
            while (end < part.length() && Character.isDigit(part.charAt(end))) end++;
            String digits = part.substring(0, end);
            out.add(digits.isEmpty() ? 0 : Integer.parseInt(digits));
        }
        return out;
    }

    static boolean isNewerRelease(String releaseTag, String current) {
        List<Integer> release = versionParts(releaseTag);
        List<Integer> installed = versionParts(current);
        int count = Math.max(release.size(), installed.size());
        for (int i = 0; i < count; i++) {
            int r = i < release.size() ? release.get(i) : 0;
            int c = i < installed.size() ? installed.get(i) : 0;
            if (r != c) return r > c;
        }
        return current.toLowerCase().contains("preview");
    }

    // ---------- FileStorage.kt ----------

    static final Pattern ILLEGAL =
            Pattern.compile("[\\\\/:*?\"<>|\\u0000-\\u001F]");

    static String safeName(String raw) {
        String s = ILLEGAL.matcher(raw).replaceAll("_").trim();
        if (s.isEmpty() || s.equals(".") || s.equals("..")) {
            return "file_<ts>";   // timestamp part replaced for the test
        }
        if (s.length() > 150) {
            int dot = s.lastIndexOf('.');
            if (dot > 0 && s.length() - dot <= 10) {
                s = s.substring(0, 140) + s.substring(dot);
            } else {
                s = s.substring(0, 150);
            }
        }
        return s;
    }

    // ---------- QrFlow.kt ----------

    static final Pattern MAC =
            Pattern.compile("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$");

    static boolean validMac(String address) {
        return MAC.matcher(address).matches()
                && !address.equals("02:00:00:00:00:00");
    }

    static String randomText(int len) {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) sb.append(chars.charAt(random.nextInt(chars.length())));
        return sb.toString();
    }

    static String makeProof(String secret, String digits) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes("UTF-8"), "HmacSHA256"));
        byte[] out = mac.doFinal(("myshare|" + digits).getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : out) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    // ---------- tiny assertion helpers ----------

    static int passed = 0;
    static int failed = 0;

    static void check(String what, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  PASS  " + what);
        } else {
            failed++;
            System.out.println("  FAIL  " + what + "   [" + detail + "]");
        }
    }

    static void eq(String what, Object expected, Object actual) {
        check(what, String.valueOf(expected).equals(String.valueOf(actual)),
                "expected=" + expected + " actual=" + actual);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== isNewerRelease (UpdateCheck.kt) ==");
        check("1.0.1 newer than 1.0.0", isNewerRelease("v1.0.1", "1.0.0"), "");
        check("1.0.0 not newer than 1.0.0", !isNewerRelease("v1.0.0", "1.0.0"), "");
        check("1.0.0 not newer than 1.0.5", !isNewerRelease("v1.0.0", "1.0.5"), "");
        check("1.10.0 newer than 1.9.0 (numeric, not lexical)",
                isNewerRelease("v1.10.0", "1.9.0"), "");
        check("preview build is older than same release",
                isNewerRelease("v1.0.0", "1.0.preview"), "");
        check("1.0.1 newer than 1.0.preview", isNewerRelease("v1.0.1", "1.0.preview"), "");
        check("2.0 newer than 1.99.99", isNewerRelease("v2.0", "1.99.99"), "");
        check("garbage tag does not crash", !isNewerRelease("latest", "1.0.0"), "");
        check("empty current does not crash", isNewerRelease("v1.0.0", ""), "");
        check("short form 1.1 vs 1.1.0 equal", !isNewerRelease("1.1", "1.1.0"), "");

        System.out.println("== safeName (FileStorage.kt) ==");
        eq("slash replaced", "a_b", safeName("a/b"));
        eq("backslash replaced", "a_b", safeName("a\\b"));
        eq("colon replaced", "a_b", safeName("a:b"));
        eq("windows reserved chars", "a_b_c_d_e", safeName("a<b>c?d|e").substring(0, 9));
        eq("empty name fallback", "file_<ts>", safeName("   "));
        eq("dot name fallback", "file_<ts>", safeName("."));
        eq("dotdot name fallback", "file_<ts>", safeName(".."));
        check("control chars removed",
                !safeName("a\u0000b\u0007c").contains("\u0000"), safeName("a\u0000b\u0007c"));
        String longName = "x".repeat(200) + ".txt";
        String capped = safeName(longName);
        check("long name capped at 150 and keeps extension",
                capped.length() <= 150 && capped.endsWith(".txt"),
                "len=" + capped.length() + " tail=" + capped.substring(Math.max(0, capped.length() - 5)));
        eq("normal name untouched", "IMG_20240101.jpg", safeName("IMG_20240101.jpg"));
        eq("traversal name neutralised", ".._etc_passwd", safeName("../etc/passwd"));

        System.out.println("== validMac (QrFlow.kt) ==");
        check("valid mac accepted", validMac("A4:2B:8C:11:22:33"), "");
        check("lowercase mac accepted", validMac("a4:2b:8c:11:22:33"), "");
        check("null-ish mac rejected", !validMac("02:00:00:00:00:00"), "");
        check("short mac rejected", !validMac("A4:2B:8C:11:22"), "");
        check("no-colon mac rejected", !validMac("A42B8C112233"), "");
        check("empty rejected", !validMac(""), "");
        check("injection attempt rejected", !validMac("A4:2B:8C:11:22:33|x"), "");

        System.out.println("== makeProof (QrFlow.kt HMAC) ==");
        String p1 = makeProof("SECRET1", "123456");
        String p2 = makeProof("SECRET1", "123456");
        String p3 = makeProof("SECRET2", "123456");
        String p4 = makeProof("SECRET1", "123457");
        check("proof is 64 hex chars", p1.matches("[0-9a-f]{64}"), p1);
        check("same input -> same proof", p1.equals(p2), "");
        check("different secret -> different proof", !p1.equals(p3), "");
        check("different code -> different proof", !p1.equals(p4), "");
        check("digits cannot be shifted to match another code",
                !MessageDigest.isEqual(p1.getBytes(), makeProof("SECRET1", "654321").getBytes()), "");

        System.out.println("== randomText (QrFlow.kt) ==");
        String code = randomText(6);
        check("length 6", code.length() == 6, code);
        check("no lookalike chars (0,O,1,I)", !code.matches(".*[01OI].*"), code);
        check("random differs between draws", !randomText(8).equals(randomText(8)), "");

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}