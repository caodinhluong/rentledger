package dev.rentledger.domain;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a bank passes on of the text that a tenant sent: with a prefix and suffix of its own, words stuck together, spaces
 * in the middle of a code, or cut off. So nothing here decides alone. {@link #codes()} are only candidates, which count if
 * an invoice has exactly this code, and the other signs help a person to choose.
 */
public final class TransferMemo {

    /** More than any bank passes on. */
    private static final int MAX_LENGTH = 2_000;
    /** RL, the month, the unit and four at random. The first releases did not shorten the unit. */
    private static final int MIN_CODE = 12;
    private static final int MAX_CODE = 40;
    private static final int RANDOM_PART = 4;
    private static final Pattern CODE_START = Pattern.compile("RL\\d{6}");
    /** Not in "phong 3/2027", which is the rent of March. */
    private static final Pattern ROOM = Pattern.compile("\\b(?:PHONG|P|CAN HO|CAN|CH|ROOM) ?(?=\\d)(?!\\d{1,2} 20\\d\\d\\b)");

    /** A tenant, written like the text of a bank. Compared with many transfers, so prepared once. */
    public record Payer(String name, String phone, String unit) {
        public Payer {
            name = words(name);
            phone = national(phone == null ? "" : phone.replaceAll("\\D", ""));
            unit = ROOM.matcher(words(unit)).replaceAll("P").replace(" ", "");
            if (!unit.isEmpty() && Character.isDigit(unit.charAt(0))) unit = "P" + unit;
        }
    }

    private final String words;
    private final String rooms;
    private final String joined;
    private final Set<String> numbers = new HashSet<>();
    private final List<Integer> codeStarts = new ArrayList<>();

    public TransferMemo(String raw) {
        words = " " + words(raw == null ? "" : raw.substring(0, Math.min(raw.length(), MAX_LENGTH))) + " ";
        rooms = ROOM.matcher(words).replaceAll("P");
        joined = words.replace(" ", "");
        for (String word : words.trim().split(" ")) numbers.add(national(word));
        Matcher m = CODE_START.matcher(joined);
        while (m.find()) codeStarts.add(m.start());
    }

    /** NGUYEN VAN AN for "Nguyễn  Văn Ân", as banks write it. */
    private static String words(String text) {
        return text == null ? "" : Normalizer.normalize(text.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", " ").trim();
    }

    /** Everything that could be a code, in the order of the text, and the longest one first where several start. */
    public List<String> codes() {
        Set<String> found = new LinkedHashSet<>();
        for (int start : codeStarts) {
            for (int end = Math.min(joined.length(), start + MAX_CODE); end >= start + MIN_CODE; end--) {
                found.add(joined.substring(start, end));
            }
        }
        return List.copyOf(found);
    }

    /** RL202612 and so on: the beginnings of all codes that {@link #partOf} could find. */
    public Set<String> months() {
        Set<String> months = new HashSet<>();
        for (int start : codeStarts) months.add(joined.substring(start, start + 8));
        return months;
    }

    /** How much of this code is there, if at most the random part at its end is missing or wrong. Otherwise 0. */
    public int partOf(String code) {
        int best = 0;
        for (int start : codeStarts) {
            int same = 0;
            while (same < code.length() && start + same < joined.length() && code.charAt(same) == joined.charAt(start + same)) same++;
            best = Math.max(best, same);
        }
        return best >= code.length() - RANDOM_PART ? best : 0;
    }

    /** With one word only, half of the tenants would be called Anh. */
    public boolean names(Payer payer) {
        return payer.name.contains(" ") && words.contains(" " + payer.name + " ");
    }

    public boolean hasPhoneOf(Payer payer) {
        return payer.phone.length() >= 9 && numbers.contains(payer.phone);
    }

    private static String national(String digits) {
        return digits.startsWith("84") && digits.length() >= 11 ? "0" + digits.substring(2) : digits;
    }

    /** P302 is also "phong 302" and "P.302". A number alone is no room: it could be the month. */
    public boolean namesUnitOf(Payer payer) {
        return !payer.unit.isEmpty() && rooms.contains(" " + payer.unit + " ");
    }
}
