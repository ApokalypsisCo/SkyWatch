package com.skywatch.atak.core;

public enum Category {
    MILITARY("Military", 'f', true, 0xFF7CB342),
    LAW("Law enforcement", 'u', true, 0xFF42A5F5),
    GOVERNMENT("Government", 'u', true, 0xFFAB47BC),
    FIRE("Fire", 'f', true, 0xFFEF5350),
    MEDICAL("Medical / rescue", 'f', true, 0xFFFFFFFF),
    UAV("Drone / UAV", 'u', true, 0xFFFFA726),
    HELICOPTER("Civil helicopter", 'n', true, 0xFF26C6DA),
    COMMERCIAL("Airline / cargo", 'n', false, 0xFFB0BEC5),
    GENERAL("General aviation", 'n', false, 0xFFD7CCC8),
    UNKNOWN("Unidentified", 'u', true, 0xFFFFEE58);

    public final String title;
    public final char defaultAffiliation;
    public final boolean defaultRingAlert;
    public final int color;

    Category(String title, char aff, boolean ring, int color) {
        this.title = title;
        this.defaultAffiliation = aff;
        this.defaultRingAlert = ring;
        this.color = color;
    }

    public static Category byName(String n, Category def) {
        for (Category c : values())
            if (c.name().equals(n))
                return c;
        return def;
    }
}
