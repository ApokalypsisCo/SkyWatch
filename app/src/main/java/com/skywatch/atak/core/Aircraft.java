package com.skywatch.atak.core;

/** Live state of one aircraft. NaN means "not reported". */
public final class Aircraft {
    public final int icao;
    public String callsign = "";
    public String squawk = "";
    public String emitter = "";          // ADS-B emitter category, e.g. A7
    public String reg = "";
    public String typeCode = "";
    public String desc = "";
    public String operator = "";
    public String listClass = "";        // Mil / Pol / Gov / Civ from the interesting-aircraft list
    public String listCategory = "";
    public String tags = "";
    public int dbFlags;                  // 1 military, 2 interesting, 4 PIA, 8 LADD
    public double lat = Double.NaN, lon = Double.NaN;
    public double altFt = Double.NaN;    // barometric unless only geometric is known
    public double geomAltFt = Double.NaN;
    public double speedKt = Double.NaN;
    public double track = Double.NaN;
    public double vertFpm = Double.NaN;
    public double turnRate = 0;          // degrees per second, derived
    public double selectedHeading = Double.NaN;
    public boolean headingTrusted;       // autopilot is flying the selected heading (not just set to some value)
    public boolean onGround;
    public long posTime;                 // ms, time the position was valid
    public long lastSeen;
    public String source = "";
    public boolean dbDone;
    private double prevTrack = Double.NaN;
    private long prevTrackTime;

    public Aircraft(int icao) {
        this.icao = icao;
    }

    public boolean hasPosition() {
        return !Double.isNaN(lat) && !Double.isNaN(lon);
    }

    public String hex() {
        String s = Integer.toHexString(icao & 0xFFFFFF).toUpperCase(java.util.Locale.US);
        while (s.length() < 6)
            s = "0" + s;
        return (icao & 0x1000000) != 0 ? "~" + s : s;
    }

    public String label() {
        if (callsign.length() > 0)
            return callsign;
        if (reg.length() > 0)
            return reg;
        return hex();
    }

    public void setTrack(double t, long time) {
        if (Double.isNaN(t))
            return;
        if (!Double.isNaN(prevTrack)) {
            double dt = (time - prevTrackTime) / 1000.0;
            if (dt >= 2 && dt <= 30) {
                double r = Geo.angleDiff(t, prevTrack) / dt;
                turnRate = Math.abs(r) > 6 ? 0 : r;
                prevTrack = t;
                prevTrackTime = time;
            } else if (dt > 30) {
                turnRate = 0;
                prevTrack = t;
                prevTrackTime = time;
            }
        } else {
            prevTrack = t;
            prevTrackTime = time;
        }
        track = t;
    }

    /** Position advanced along the current track to the given time (at most 30 s of dead reckoning). */
    public double[] positionAt(long now) {
        if (!hasPosition())
            return null;
        double dt = Math.min(30, Math.max(0, (now - posTime) / 1000.0));
        if (onGround || Double.isNaN(speedKt) || Double.isNaN(track) || dt < 0.5)
            return new double[] { lat, lon };
        return Geo.destination(lat, lon, track, speedKt * Geo.KT_TO_MS * dt);
    }
}
