package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Forgiving text matching for searches: every word typed has to be found, in any order, ignoring case,
 * punctuation and spacing, with common abbreviations treated alike (Dept = Department) and small filler
 * words ignored. A phrase in double quotes has to match as written.
 */
public final class Words {
    private static final String[][] ALIASES = {
            { "DEPARTMENT", "DEPT" }, { "CORPORATION", "CORP" }, { "COMPANY", "CO" }, { "INTERNATIONAL", "INTL" },
            { "MANAGEMENT", "MGMT" }, { "SERVICES", "SVC" }, { "SERVICE", "SVC" }, { "SVCS", "SVC" },
            { "ASSOCIATION", "ASSN" }, { "INCORPORATED", "INC" }, { "LIMITED", "LTD" }, { "UNIVERSITY", "UNIV" },
            { "AUTHORITY", "AUTH" }, { "NATIONAL", "NATL" } };
    private static final String[] FILLER = { "OF", "THE", "AND", "A" };

    private Words() {
    }

    /** Upper case, punctuation turned into spaces, abbreviations made alike, filler removed, words joined by one space. */
    public static String normalize(String s) {
        StringBuilder out = new StringBuilder(s.length());
        StringBuilder w = new StringBuilder();
        for (int i = 0; i <= s.length(); i++) {
            char c = i < s.length() ? Character.toUpperCase(s.charAt(i)) : ' ';
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))
                w.append(c);
            else if (w.length() > 0) {
                String word = canonical(w.toString());
                if (word.length() > 0) {
                    if (out.length() > 0)
                        out.append(' ');
                    out.append(word);
                }
                w.setLength(0);
            }
        }
        return out.toString();
    }

    private static String canonical(String w) {
        for (String f : FILLER)
            if (f.equals(w))
                return "";
        for (String[] a : ALIASES)
            if (a[0].equals(w))
                return a[1];
        return w;
    }

    /** A prepared search: the words (or quoted phrases) that must all be found. */
    public static final class Query {
        final List<String> words = new ArrayList<String>();

        public boolean isEmpty() {
            return words.isEmpty();
        }
    }

    public static Query parse(String q) {
        Query out = new Query();
        boolean quoted = false;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i <= q.length(); i++) {
            char c = i < q.length() ? q.charAt(i) : ' ';
            if (c == '"') {
                add(out, cur.toString(), quoted);
                cur.setLength(0);
                quoted = !quoted;
            } else if (c == ' ' && !quoted) {
                add(out, cur.toString(), false);
                cur.setLength(0);
            } else
                cur.append(c);
        }
        return out;
    }

    private static void add(Query q, String s, boolean phrase) {
        String n = normalize(s);
        if (n.length() == 0)
            return;
        if (phrase)
            q.words.add(n);
        else
            for (String w : n.split(" "))
                q.words.add(w);
    }

    /** True when every word of the query is somewhere in the text. */
    public static boolean matches(Query q, String text) {
        if (q.words.isEmpty())
            return false;
        String n = normalize(text);
        String compact = null;
        for (String w : q.words) {
            if (n.contains(w))
                continue;
            if (compact == null)
                compact = n.replace(" ", "");
            if (!compact.contains(w.replace(" ", "")))
                return false;
        }
        return true;
    }

    public static boolean matches(String query, String text) {
        return matches(parse(query), text);
    }

    /** Letters and digits only, upper case: "G-IV" and "g iv" become "GIV". */
    public static String compact(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toUpperCase(s.charAt(i));
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))
                b.append(c);
        }
        return b.toString();
    }

    /** Edit distance, for "did you mean". */
    public static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++)
            prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++)
                cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1,
                        prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    public static String lower(String s) {
        return s.toLowerCase(Locale.US);
    }
}
