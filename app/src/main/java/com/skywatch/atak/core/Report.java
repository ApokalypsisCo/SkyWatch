package com.skywatch.atak.core;

/** One partial update from any source. NaN and empty strings mean "no information". */
public final class Report {
    public int icao;
    public String callsign = "", squawk = "", emitter = "", reg = "", typeCode = "", desc = "", operator = "";
    public int dbFlags;
    public double lat = Double.NaN, lon = Double.NaN, altFt = Double.NaN, geomAltFt = Double.NaN;
    public double speedKt = Double.NaN, track = Double.NaN, vertFpm = Double.NaN;
    public double selectedHeading = Double.NaN;
    /** True when the aircraft reports that its autopilot is actually flying the selected heading. */
    public boolean headingTrusted;
    /** True for a complete aircraft record (a JSON feed), so a missing field means "no longer reported". */
    public boolean snapshot;
    /** True when the feed reports an emergency code in every report instead of a squawk. */
    public boolean emergencyFeed;
    public Boolean onGround;
    public double ageSec;       // age of the position when received
    public String source = "";

    public Report(int icao, String source) {
        this.icao = icao;
        this.source = source;
    }
}
