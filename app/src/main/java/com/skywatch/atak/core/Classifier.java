package com.skywatch.atak.core;

import java.util.Locale;
import java.util.regex.Pattern;

public final class Classifier {
    private static final Pattern LAW = Pattern.compile(
            "\\b(POLICE|SHERIFF'?S?|STATE PATROL|HIGHWAY PATROL|STATE TROOPERS?|LAW ENFORCEMENT|CONSTABULARY|"
                    + "BORDER PROTECTION|BORDER PATROL|HOMELAND SECURITY|DEPARTMENT OF JUSTICE|DEPT OF JUSTICE|"
                    + "FEDERAL BUREAU|DRUG ENFORCEMENT|MARSHALS? SERVICE|GENDARMERIE|POLIZEI|CARABINIERI)\\b");
    private static final Pattern FIRE = Pattern.compile(
            "\\b(FIRE DEPARTMENT|FIRE DEPT|FIRE RESCUE|FIRE AUTHORITY|FIRE DISTRICT|CAL ?FIRE|FOREST SERVICE|"
                    + "FORESTRY|BUREAU OF LAND MANAGEMENT|FIREFIGHT\\w*|AIR ?TANKER)\\b");
    private static final Pattern MEDICAL = Pattern.compile(
            "\\b(AIR AMBULANCE|MEDEVAC|MEDIVAC|MEDFLIGHT|MED FLIGHT|LIFE ?FLIGHT|AIR METHODS|PHI HEALTH|"
                    + "AIR MEDICAL|MEDICAL TRANSPORT|FLIGHT FOR LIFE|AIR EVAC|HOSPITAL|SEARCH AND RESCUE)\\b");
    private static final Pattern GOV = Pattern.compile(
            "\\b(UNITED STATES GOVERNMENT|US GOVERNMENT|DEPARTMENT OF|DEPT OF|STATE OF|NASA|NOAA|"
                    + "FEDERAL AVIATION ADMINISTRATION|MINISTRY OF|GOVERNMENT OF)\\b");
    private static final Pattern MIL = Pattern.compile(
            "\\b(AIR FORCE|US ARMY|UNITED STATES ARMY|US NAVY|UNITED STATES NAVY|MARINE CORPS|COAST ?GUARD|"
                    + "AIR NATIONAL GUARD|ARMY NATIONAL GUARD|ROYAL NAVY)\\b");
    private static final Pattern AIRLINE_CALL = Pattern.compile("^[A-Z]{3}\\d[0-9A-Z]{0,4}$");

    private Classifier() {
    }

    public static Category classify(Aircraft a, TypeTable types) {
        String who = (a.operator + " " + a.desc).toUpperCase(Locale.US);
        String list = a.listCategory.toUpperCase(Locale.US);
        TypeTable.Info t = types == null ? null : types.get(a.typeCode);
        boolean uav = "B6".equals(a.emitter) || (t != null && t.kind == 'Q') || "DRON".equals(a.typeCode);

        if (list.contains("FIRE"))
            return Category.FIRE;
        if (list.contains("FLYING DOCTORS"))
            return Category.MEDICAL;
        if ("Pol".equalsIgnoreCase(a.listClass) || list.contains("POLICE"))
            return Category.LAW;
        if ("Mil".equalsIgnoreCase(a.listClass) || (a.dbFlags & 1) != 0 || MIL.matcher(who).find())
            return Category.MILITARY;
        if (LAW.matcher(who).find())
            return Category.LAW;
        if (FIRE.matcher(who).find())
            return Category.FIRE;
        if (MEDICAL.matcher(who).find() || a.callsign.startsWith("LIFEGRD") || a.callsign.startsWith("MEDEVAC"))
            return Category.MEDICAL;
        // the US military address block
        if ((a.icao >= 0xADF7C8 && a.icao <= 0xAFFFFF))
            return Category.MILITARY;
        if ("Gov".equalsIgnoreCase(a.listClass) || GOV.matcher(who).find())
            return Category.GOVERNMENT;
        if (uav)
            return Category.UAV;
        if ("A7".equals(a.emitter) || (t != null && t.kind == 'H'))
            return Category.HELICOPTER;
        if ("A3".equals(a.emitter) || "A4".equals(a.emitter) || "A5".equals(a.emitter)
                || (AIRLINE_CALL.matcher(a.callsign).matches() && !a.callsign.equals(a.reg)))
            return Category.COMMERCIAL;
        if (a.reg.length() > 0 || a.typeCode.length() > 0 || a.emitter.equals("A1") || a.emitter.equals("A2")
                || a.emitter.startsWith("B"))
            return Category.GENERAL;
        return Category.UNKNOWN;
    }

    /** CoT / MIL-STD-2525 type for the aircraft with the chosen affiliation (f, h, n or u). */
    public static String cotType(Aircraft a, Category c, char affiliation, TypeTable types) {
        TypeTable.Info t = types == null ? null : types.get(a.typeCode);
        char kind = t != null ? t.kind : 'F';
        if ("A7".equals(a.emitter))
            kind = 'H';
        if (c == Category.UAV || "B6".equals(a.emitter))
            kind = 'Q';
        if (t == null && c == Category.HELICOPTER)
            kind = 'H';
        String base = "a-" + affiliation + "-A-" + (c == Category.MILITARY ? "M" : "C");
        if (kind == 'H')
            return base + "-H";
        if (kind == 'Q')
            return c == Category.MILITARY ? base + "-F-Q" : base + "-F-q";
        if (kind == 'L')
            return base + "-L";
        return base + "-F";
    }
}
