import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Checks what scripts/release.sh cannot read with aapt2 or apksigner: the strings the build put into the code of a
 * release APK. Run with `java scripts/ReleaseApkCheck.java <apk> <owner/name> <commit> [<admin PIN>]`.
 *
 * Passes (exit 0) only if the APK's code holds
 * - exactly one admin PIN hash, which the default PIN 1234 does not open and, if a PIN is given, that PIN opens;
 * - the update repository;
 * - the commit, and not as "<commit>-dirty".
 *
 * Prints one line per problem and exits with 1 otherwise. Never prints a PIN or a hash.
 */
public class ReleaseApkCheck {
    private static final Pattern HASH = Pattern.compile("pbkdf2-sha256:(\\d{1,7}):([0-9a-f]{2,128}):([0-9a-f]{2,128})");

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || args.length > 4) {
            System.err.println("Usage: java ReleaseApkCheck.java <apk> <owner/name> <commit> [<admin PIN>]");
            System.exit(2);
        }
        String repository = args[1];
        String commit = args[2];
        String pin = args.length == 4 ? args[3] : null;

        // ISO-8859-1 keeps every byte as one char, so ASCII strings in the dex files are found as they are.
        StringBuilder code = new StringBuilder();
        try (ZipFile zip = new ZipFile(args[0])) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().matches("classes\\d*\\.dex")) continue;
                code.append(new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.ISO_8859_1));
                code.append('\n');
            }
        }

        List<String> problems = new ArrayList<>();
        if (code.length() == 0) problems.add("no classes*.dex in the APK");

        Set<String> hashes = new LinkedHashSet<>();
        Matcher m = HASH.matcher(code);
        while (m.find()) hashes.add(m.group());
        if (hashes.size() != 1) {
            problems.add("expected exactly one admin PIN hash in the code, found " + hashes.size());
        } else {
            Matcher one = HASH.matcher(hashes.iterator().next());
            one.matches();
            int iterations = Integer.parseInt(one.group(1));
            byte[] salt = HexFormat.of().parseHex(one.group(2));
            byte[] expected = HexFormat.of().parseHex(one.group(3));
            if (opens("1234", salt, iterations, expected)) problems.add("the default PIN 1234 opens this APK");
            if (pin != null && !opens(pin, salt, iterations, expected)) {
                problems.add("the given admin PIN does not open this APK");
            }
        }

        if (!containsWord(code, repository)) problems.add("the update repository " + repository + " is not in the code");
        if (code.indexOf(commit + "-dirty") >= 0) {
            problems.add("built from a working tree with uncommitted changes (" + commit + "-dirty)");
        } else if (!containsWord(code, commit)) {
            problems.add("the commit " + commit + " is not in the code");
        }

        for (String problem : problems) System.out.println("PROBLEM: " + problem);
        System.exit(problems.isEmpty() ? 0 : 1);
    }

    /**
     * True if [word] occurs with no letter, digit, '-', '.', '_' or '/' directly after it. What stands before it is
     * not looked at: in a dex file that is the string's length, which can be any byte.
     */
    private static boolean containsWord(CharSequence text, String word) {
        return Pattern.compile(Pattern.quote(word) + "(?![A-Za-z0-9._/-])").matcher(text).find();
    }

    private static boolean opens(String pin, byte[] salt, int iterations, byte[] expected) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, iterations, expected.length * 8);
        byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        return java.security.MessageDigest.isEqual(derived, expected);
    }
}
