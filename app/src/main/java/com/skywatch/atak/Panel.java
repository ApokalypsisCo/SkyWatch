package com.skywatch.atak;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.toolbar.widgets.TextContainer;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.map.CameraController;
import com.skywatch.atak.core.Aircraft;
import com.skywatch.atak.core.AircraftDb;
import com.skywatch.atak.core.AlertEngine;
import com.skywatch.atak.core.Category;
import com.skywatch.atak.core.Config;
import com.skywatch.atak.core.Geo;
import com.skywatch.atak.core.Limits;
import com.skywatch.atak.core.TypeTable;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** The side panel. */
public final class Panel extends DropDownReceiver implements DropDown.OnStateListener, Engine.Listener {
    public static final String SHOW = "com.skywatch.atak.SHOW";
    private static final String[] TABS = { "Aircraft", "Alerts", "Watch", "Zones", "Receiver", "Setup", "Manual" };
    private static final int LOST_GREY = 0xFF9E9E9E;
    private static final String[] AFF_NAMES = { "Friendly", "Hostile", "Neutral", "Unknown" };
    private static final char[] AFF = { 'f', 'h', 'n', 'u' };
    private static final int[] RING_COLORS = { 0xFFF44336, 0xFFFF9800, 0xFFFFEB3B, 0xFF4CAF50, 0xFF03A9F4,
            0xFFE040FB, 0xFFFFFFFF };
    private static final String[] COLOR_NAMES = { "Red", "Orange", "Yellow", "Green", "Blue", "Purple", "White" };

    private final Engine engine;
    private final Ui ui;
    private final LinearLayout root, tabs, content;
    private final ScrollView scroll;
    private int tab;
    private int detail = -1;
    private int manualSection = -1;
    /** Setup sections the user has opened; kept across redraws. */
    private final java.util.Set<String> openSections = new java.util.HashSet<String>();
    private boolean open;
    private long lastDraw;
    private TextView liveStatus, healthView, replayView;
    private boolean picking;

    Panel(MapView mapView, Engine engine) {
        super(mapView);
        this.engine = engine;
        ui = new Ui(mapView.getContext());
        openSections.add("Receiver health");
        openSections.add("Recent alerts");
        root = ui.column();
        root.setBackgroundColor(Ui.BG);
        tabs = ui.row();
        final HorizontalScrollView hs = new HorizontalScrollView(ui.c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(tabs);
        root.addView(hs);
        // a thin line under the tabs shows how far they scroll, so the last tabs (Manual) are easy to find
        final View bar = new View(ui.c) {
            private final android.graphics.Paint paint = new android.graphics.Paint();

            @Override
            protected void onDraw(android.graphics.Canvas canvas) {
                View inner = hs.getChildAt(0);
                int total = inner == null ? 0 : inner.getWidth(), view = hs.getWidth(), w = getWidth(), h = getHeight();
                if (total <= view || view <= 0 || w <= 0)
                    return;
                paint.setColor(0x33FFFFFF);
                canvas.drawRect(0, 0, w, h, paint);
                float thumb = w * (float) view / total;
                float x = (w - thumb) * hs.getScrollX() / (total - view);
                paint.setColor(0xFF8FC4FF);
                canvas.drawRect(x, 0, x + thumb, h, paint);
            }
        };
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(3)));
        hs.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int sx, int sy, int ox, int oy) {
                bar.invalidate();
            }
        });
        hs.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                bar.invalidate();
            }
        });
        scroll = new ScrollView(ui.c);
        content = ui.column();
        content.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!SHOW.equals(intent.getAction()))
            return;
        if (!isVisible()) {
            showDropDown(root, HALF_WIDTH, FULL_HEIGHT, FULL_WIDTH, HALF_HEIGHT, false, this);
        }
        open = true;
        draw();
        engine.setListener(this);
        adviseBackground();
    }

    @Override
    protected void disposeImpl() {
        endPick();
        engine.setListener(null);
    }

    @Override
    public void onDropDownSelectionRemoved() {
    }

    @Override
    public void onDropDownClose() {
        open = false;
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    @Override
    public void onDropDownVisible(boolean v) {
        open = v;
        if (v)
            draw();
    }

    @Override
    public void onPackage(final java.io.File f) {
        importFile(f);
    }

    @Override
    public void onTick() {
        if (!open)
            return;
        if (liveStatus != null)
            liveStatus.setText(statusText());
        long now = System.currentTimeMillis();
        if (healthView != null)
            healthView.setText(engine.receiver.health(now));
        if (replayView != null)
            replayView.setText(engine.receiver.replayStatus());
        // only the live lists redraw by themselves; forms stay put while being used
        if ((tab == 0 && detail < 0 || tab == 1) && now - lastDraw >= 3000)
            draw();
    }

    private void go(int t) {
        tab = t;
        detail = -1;
        manualSection = -1;
        engine.select(-1);
        draw();
        scroll.scrollTo(0, 0);
    }

    private View.OnClickListener tabClick(final int t) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                go(t);
            }
        };
    }

    private void draw() {
        lastDraw = System.currentTimeMillis();
        tabs.removeAllViews();
        for (int i = 0; i < TABS.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
            tabs.addView(ui.pill(TABS[i], i == tab, tabClick(i)), p);
        }
        content.removeAllViews();
        liveStatus = null;
        healthView = null;
        replayView = null;
        try {
            if (tab == 0 && detail >= 0)
                drawDetail();
            else if (tab == 0)
                drawAircraft();
            else if (tab == 1)
                drawAlerts();
            else if (tab == 2)
                drawWatch();
            else if (tab == 3)
                drawZones();
            else if (tab == 4)
                drawReceiver();
            else if (tab == 5)
                drawSetup();
            else
                drawManual();
        } catch (RuntimeException e) {
            Log.e("SkyWatch", "panel", e);
            ui.note(content, "Display error: " + e);
        }
    }

    private static int a0(Engine.View v) {
        return v.a.icao;
    }

    private void toast(String s) {
        Toast.makeText(ui.c, s, Toast.LENGTH_LONG).show();
    }

    private void saved() {
        engine.save();
        engine.snapshotsAsync();
        draw();
    }

    private boolean advised;

    private void sourcesChanged() {
        engine.save();
        engine.restartSources();
        draw();
    }

    /** Once, the first time SkyWatch is opened: suggests letting ATAK run in the background. */
    private void adviseBackground() {
        final Config c = engine.config;
        if (advised || c.backgroundAsked || engine.keepAlive.batteryExempt())
            return;
        advised = true;
        c.backgroundAsked = true;
        engine.save();
        ui.advise("Keep ATAK running",
                "Android stops apps that run in the background, and with the screen off or ATAK in the "
                        + "background that can end reception or close ATAK, especially on a long drive.\n\n"
                        + "Open ATAK's settings page now? Tap Battery there and choose Unrestricted. You can do "
                        + "this later from Setup, Keeping reception running. SkyWatch also keeps the processor "
                        + "awake while it is receiving.",
                "Open settings", "Not now", new Ui.Agreed() {
                    @Override
                    public void accept(boolean doNotShow) {
                        c.keepPromptOff = doNotShow;
                        engine.save();
                        toast(engine.keepAlive.requestExemption());
                    }
                }, new Ui.Agreed() {
                    @Override
                    public void accept(boolean doNotShow) {
                        c.keepPromptOff = doNotShow;
                        engine.save();
                    }
                });
    }

    private static String affName(char c) {
        for (int i = 0; i < AFF.length; i++)
            if (AFF[i] == c)
                return AFF_NAMES[i];
        return "Category default";
    }

    private String statusText() {
        String centre = "SELF".equals(engine.config.centerMode) ? "my position"
                : "MAP".equals(engine.config.centerMode) ? "map centre" : "pinned point";
        return engine.sourceStatus() + "\nCentre: " + centre
                + (engine.center == null ? " (not available yet)" : "") + (engine.config.muted ? "\nALERTS MUTED" : "");
    }

    // ------------------------------------------------------------ consent

    private void enableOnline() {
        final Config c = engine.config;
        final Runnable on = new Runnable() {
            @Override
            public void run() {
                c.onlineAccepted = true;
                c.online = true;
                sourcesChanged();
            }
        };
        if (c.onlineAccepted && c.onlineNoWarn) {
            on.run();
            return;
        }
        ui.consent("Online tracking sends information out",
                "While online tracking is on, SkyWatch repeatedly sends the following to adsb.fi and/or "
                        + "adsb.lol, which are run by third parties:\n\n"
                        + "- the centre of your search area, rounded to about 1 km. With the centre set to "
                        + "My position, this is roughly where you are.\n"
                        + "- the search radius.\n"
                        + "- your IP address and the app name, as with any internet request.\n\n"
                        + "These services may log what they receive. Do not use online tracking if revealing "
                        + "your location or interest in an area would be a risk. A local receiver needs no "
                        + "online queries.",
                new Ui.Agreed() {
                    @Override
                    public void accept(boolean doNotShow) {
                        c.onlineNoWarn = doNotShow;
                        on.run();
                    }
                });
    }

    private void downloadDatabase() {
        final Config c = engine.config;
        final Runnable go = new Runnable() {
            @Override
            public void run() {
                engine.updateDatabaseOnline();
                draw();
            }
        };
        if (c.dbNoWarn) {
            go.run();
            return;
        }
        ui.consent("Database download uses the internet",
                "SkyWatch will download about 10 MB from raw.githubusercontent.com (the tar1090-db aircraft "
                        + "database and the plane-alert-db list), which is run by a third party. The server sees "
                        + "your IP address and the app name, as with any internet request. Nothing about your "
                        + "location or your aircraft is sent.",
                new Ui.Agreed() {
                    @Override
                    public void accept(boolean doNotShow) {
                        c.dbNoWarn = doNotShow;
                        engine.save();
                        go.run();
                    }
                });
    }

    private void checkUpdate() {
        final Config c = engine.config;
        final Runnable go = new Runnable() {
            @Override
            public void run() {
                engine.checkForUpdate(Sources.VERSION);
                draw();
            }
        };
        if (c.updateNoWarn) {
            go.run();
            return;
        }
        ui.consent("Update check uses the internet",
                "SkyWatch will read one small file from raw.githubusercontent.com (the SkyWatch project page "
                        + "on GitHub, run by a third party) to see whether a newer version exists. The server sees "
                        + "your IP address and the app name and version, as with any internet request. Nothing "
                        + "about your location or your aircraft is sent, and nothing is installed.",
                new Ui.Agreed() {
                    @Override
                    public void accept(boolean doNotShow) {
                        c.updateNoWarn = doNotShow;
                        engine.save();
                        go.run();
                    }
                });
    }

    private void enableRoutes() {
        final Config c = engine.config;
        final Runnable on = new Runnable() {
            @Override
            public void run() {
                c.routeAccepted = true;
                c.routeLookup = true;
                sourcesChanged();
            }
        };
        if (c.routeAccepted && c.routeNoWarn) {
            on.run();
            return;
        }
        ui.consent("Route lookup sends information out",
                "While route lookup is on, SkyWatch sends airline-style callsigns of aircraft it receives "
                        + "(some military callsigns look the same) to adsbdb.com, a third party. It also sees "
                        + "your IP address. The callsigns can suggest which area you are watching. This applies "
                        + "even if the aircraft came from your own receiver.",
                new Ui.Agreed() {
                    @Override
                    public void accept(boolean doNotShow) {
                        c.routeNoWarn = doNotShow;
                        on.run();
                    }
                });
    }

    // ------------------------------------------------------------ aircraft

    private static final String[] SORT_NAMES = { "Nearest", "Highest altitude", "Lowest altitude", "Fastest" };

    private void drawAircraft() {
        liveStatus = ui.text(content, statusText(), 12, Ui.DIM, false);
        if (engine.config.running && !engine.config.online && "OFF".equals(engine.config.local))
            ui.buttons(content, option("Turn on online tracking", true, new Runnable() {
                @Override
                public void run() {
                    enableOnline();
                }
            }));
        List<Engine.View> list = engine.views;
        int lostN = engine.lostCount();
        ui.heading(content, (list.size() - lostN) + " aircraft" + (lostN > 0 ? ", " + lostN + " lost" : ""));
        ui.buttons(content, ui.pill("Sort: " + SORT_NAMES[engine.config.sortBy], false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                ui.choose("Sort the list by", SORT_NAMES, new Ui.Index() {
                    @Override
                    public void accept(int i) {
                        engine.config.sortBy = i;
                        saved();
                    }
                });
            }
        }));
        int shown = 0;
        for (final Engine.View v : list) {
            if (shown++ >= 80) {
                ui.note(content, "Showing the first 80. All are on the map.");
                break;
            }
            Aircraft a = v.a;
            final int ink = v.lost ? LOST_GREY : v.category.color;
            LinearLayout card = ui.card(content, ink, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    detail = v.a.icao;
                    engine.select(detail);
                    draw();
                    scroll.scrollTo(0, 0);
                }
            });
            String head = (v.watch != null ? "* " : "") + a.label();
            if (a.reg.length() > 0 && !a.reg.equals(a.label()))
                head += "  " + a.reg;
            ui.text(card, head, 15, v.lost ? LOST_GREY : Color.WHITE, true);
            if (v.lost)
                ui.text(card, "SIGNAL LOST " + Engine.ago(System.currentTimeMillis() - v.lostAt) + " ago, last known position",
                        12, LOST_GREY, true);
            TypeTable.Info t = engine.types.get(a.typeCode);
            String what = t != null ? t.name : a.desc.length() > 0 ? a.desc : a.typeCode;
            ui.text(card, v.category.title + (what.length() > 0 ? " - " + what : ""), 13, ink, false);
            StringBuilder s = new StringBuilder();
            if (!Double.isNaN(v.distance))
                s.append(engine.config.distance(v.distance)).append(' ').append(Geo.compass(v.bearing)).append("  ");
            else if (!a.hasPosition())
                s.append("no position  ");
            if (!Double.isNaN(a.altFt))
                s.append(a.onGround ? "ground" : Math.round(a.altFt) + " ft").append("  ");
            if (!Double.isNaN(a.speedKt))
                s.append(Math.round(a.speedKt)).append(" kt");
            ui.note(card, s.toString());
            if (t != null)
                ui.note(card, "Max " + t.maxKt + (t.maxKt.startsWith("Mach") ? "" : " kt")
                        + (t.ceilingFt.length() > 0 ? ", ceiling " + t.ceilingFt + " ft" : "")
                        + (t.crew.length() > 0 ? ", crew " + t.crew : ""));
            if (v.lost)
                continue;
            if (AlertEngine.emergency(a.squawk) != null)
                ui.text(card, "SQUAWK " + a.squawk + " " + AlertEngine.emergency(a.squawk), 13, 0xFFFF5252, true);
            if (v.prediction != null)
                ui.text(card, "Approaching: " + AlertEngine.clock(v.prediction.secondsToEntry), 13, 0xFFFFAB40, true);
            else if (v.routeNote != null)
                ui.text(card, v.routeNote, 12, 0xFFFFAB40, false);
        }
    }

    private static String lostTime(int minutes) {
        if (minutes <= 0)
            return "until cleared";
        return minutes < 60 ? minutes + " min" : (minutes / 60) + " h";
    }

    private Engine.View find(int icao) {
        Aircraft a = engine.store.get(icao);
        if (a == null)
            return engine.lostView(icao);
        return engine.view(a, System.currentTimeMillis());
    }

    private void drawDetail() {
        final Engine.View v = find(detail);
        ui.buttons(content, ui.pill("Back", false, tabClick(0)), ui.pill("Refresh", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                draw();
            }
        }));
        if (v == null) {
            ui.note(content, "This aircraft is no longer being received.");
            return;
        }
        final Aircraft a = v.a;
        ui.text(content, a.label(), 20, v.lost ? LOST_GREY : Color.WHITE, true);
        engine.photos.addTo(ui, content, a.typeCode, a.reg, a.hex());
        if (v.lost)
            ui.buttons(content, ui.pill("Remove from map", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    engine.forgetLost(a0(v));
                    detail = -1;
                    draw();
                }
            }));
        ui.buttons(content, ui.pill("Show on map", true, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                if (!Double.isNaN(v.lat)) {
                    engine.highlight(a0(v));
                    CameraController.Programmatic.panTo(getMapView().getRenderer3(), new GeoPoint(v.lat, v.lon), true);
                }
            }
        }), ui.pill("Send to team", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                engine.share(v);
                toast("Sent to team");
            }
        }));
        ui.buttons(content, ui.pill("Clear highlight", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                engine.clearHighlight();
                toast("Highlight cleared");
            }
        }));
        if (v.watch != null && v.watch.note.length() > 0)
            ui.text(content, "Watch list note: " + v.watch.note, 13, 0xFFFFD28A, false);
        ui.buttons(content, ui.pill("Watch this aircraft", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                addWatch(a.reg.length() > 0 ? new Config.Watch(Config.WatchKind.TAIL, a.reg)
                        : new Config.Watch(Config.WatchKind.HEX, a.hex()));
            }
        }), ui.pill("Watch this type", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                if (a.typeCode.length() == 0)
                    toast("Type unknown");
                else
                    addWatch(new Config.Watch(Config.WatchKind.TYPE, a.typeCode));
            }
        }));
        final String noteHex = a.hex().replace("~", "");
        ui.buttons(content, ui.pill(engine.receiver.notes.get(noteHex).length() == 0 ? "Add note" : "Edit note", false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        editNote(noteHex);
                    }
                }));
        final String photoKey = TypePhotos.aircraftKey(a.reg, a.hex());
        final String photoName = a.reg.length() > 0 ? a.reg : a.hex();
        final boolean mine = engine.photos.hasAircraft(a.reg, a.hex());
        ui.buttons(content, ui.pill(mine ? "Change my photo" : "Add photo of this aircraft", false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        pickPhoto(true, photoKey, photoName);
                    }
                }));
        if (mine)
            ui.buttons(content, ui.pill("Remove my photo", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    engine.photos.remove(true, photoKey);
                    engine.photos.remove(true, TypePhotos.aircraftKey("", a.hex()));
                    toast("Photo removed");
                    draw();
                }
            }));
        final String typeKey = a.typeCode.trim().toUpperCase(Locale.US);
        if (typeKey.matches("[A-Z0-9]{2,4}"))
            ui.buttons(content, ui.pill(engine.photos.has(false, typeKey) ? "Change type photo (" + typeKey + ")"
                    : "Add type photo (" + typeKey + ")", false, new View.OnClickListener() {
                        @Override
                        public void onClick(View x) {
                            pickPhoto(false, typeKey, typeKey);
                        }
                    }));
        final boolean following = engine.isFollowing(a.icao);
        ui.buttons(content, ui.pill(following ? "Stop following" : "Follow beyond range", following,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        if (following)
                            engine.unfollow(a.icao);
                        else
                            engine.follow(a.icao, false);
                        draw();
                    }
                }));
        if (!following && !engine.config.online)
            ui.note(content, "Following beyond range needs online tracking. A receiver only hears aircraft within "
                    + "its own range.");
        ui.text(content, engine.details(v), 14, Color.WHITE, false).setTextIsSelectable(true);
    }

    // ------------------------------------------------------------ alerts

    private void drawAlerts() {
        ui.buttons(content, ui.pill(engine.config.muted ? "Unmute" : "Mute", engine.config.muted,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        if (engine.config.muted) {
                            engine.config.muted = false;
                            saved();
                            return;
                        }
                        ui.confirm("Mute alerts?",
                                "No vibration or tone for any alert, including emergency squawks, until you unmute.",
                                "Mute", new Runnable() {
                                    @Override
                                    public void run() {
                                        engine.config.muted = true;
                                        saved();
                                    }
                                });
                    }
                }), ui.pill("Clear", false, new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        ui.confirm("Clear alerts?",
                                "This erases the alert list and removes SkyWatch notifications and approach lines.",
                                "Clear", new Runnable() {
                                    @Override
                                    public void run() {
                                        engine.log.clear();
                                        engine.clearApproachLines();
                                        engine.alerter.clearNotifications();
                                        draw();
                                    }
                                });
                    }
                }));
        ui.buttons(content, ui.pill("Phone notifications " + (engine.config.notifications ? "ON" : "OFF"),
                engine.config.notifications, new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        if (!engine.config.notifications) {
                            engine.config.notifications = true;
                            saved();
                            return;
                        }
                        ui.confirm("Turn off phone notifications?",
                                "SkyWatch will stop posting notifications and remove the ones already showing.",
                                "Turn off", new Runnable() {
                                    @Override
                                    public void run() {
                                        engine.config.notifications = false;
                                        engine.alerter.clearNotifications();
                                        saved();
                                    }
                                });
                    }
                }), ui.pill("Emergency alerts " + (engine.config.emergencyEnabled ? "ON" : "OFF"),
                        engine.config.emergencyEnabled, new View.OnClickListener() {
                            @Override
                            public void onClick(View x) {
                                if (!engine.config.emergencyEnabled) {
                                    engine.config.emergencyEnabled = true;
                                    saved();
                                    return;
                                }
                                ui.confirm("Turn off emergency alerts?",
                                        "No alerts for squawks 7500, 7600 or 7700 until you turn them back on.",
                                        "Turn off", new Runnable() {
                                            @Override
                                            public void run() {
                                                engine.config.emergencyEnabled = false;
                                                saved();
                                            }
                                        });
                            }
                        }));
        ui.buttons(content, ui.pill("Respect do-not-disturb " + (engine.config.respectDnd ? "ON" : "OFF"),
                engine.config.respectDnd, new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        if (!engine.config.respectDnd) {
                            engine.config.respectDnd = true;
                            saved();
                            return;
                        }
                        ui.confirm("Turn off respect for do-not-disturb?",
                                "SkyWatch alerts will vibrate and sound even when the phone is in do-not-disturb mode.",
                                "Turn off", new Runnable() {
                                    @Override
                                    public void run() {
                                        engine.config.respectDnd = false;
                                        saved();
                                    }
                                });
                    }
                }));
        ui.note(content, "Mute silences vibration and tone; notifications are posted silently. With respect for "
                + "do-not-disturb on, the phone's do-not-disturb mode silences alert vibration and tones too.");
        if (engine.approachLines() > 0)
            ui.buttons(content, option("Clear approach lines (" + engine.approachLines() + ")", false, new Runnable() {
                @Override
                public void run() {
                    ui.confirm("Clear approach lines?", "This removes the lasting approach lines from the map.",
                            "Clear", new Runnable() {
                                @Override
                                public void run() {
                                    engine.clearApproachLines();
                                    draw();
                                }
                            });
                }
            }));
        drawQuietAndHistory();
        ui.heading(content, "Recent alerts").setTag("section");
        if (engine.log.isEmpty())
            ui.note(content, "No alerts yet.");
        SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.US);
        for (final AlertEngine.Event e : engine.log) {
            int color = e.kind == AlertEngine.Kind.EMERGENCY ? 0xFFFF1744
                    : e.kind == AlertEngine.Kind.RING ? 0xFFFF9800
                            : e.kind == AlertEngine.Kind.APPROACH ? 0xFFFFEB3B : Ui.ACCENT;
            LinearLayout card = ui.card(content, color, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    openAlert(e.icao, e.time, e.title, e.text);
                }
            });
            ui.text(card, f.format(new Date(e.time)) + "  " + e.title, 13, Color.WHITE, true);
            ui.note(card, e.text);
        }
        collapseSections();
    }

    private String clock(int min) {
        return com.skywatch.atak.core.Quiet.clock(min);
    }

    private void pickTime(final int current, final Ui.IntValue done) {
        new android.app.TimePickerDialog(ui.c, new android.app.TimePickerDialog.OnTimeSetListener() {
            @Override
            public void onTimeSet(android.widget.TimePicker view, int hour, int minute) {
                done.accept(hour * 60 + minute);
            }
        }, current / 60, current % 60, true).show();
    }

    private void drawQuietAndHistory() {
        final Config c = engine.config;
        ui.heading(content, "Quiet hours").setTag("section");
        ui.buttons(content, option(c.quietEnabled ? "Quiet hours ON" : "Quiet hours OFF", c.quietEnabled, new Runnable() {
            @Override
            public void run() {
                c.quietEnabled = !c.quietEnabled;
                saved();
            }
        }), option("Emergencies still sound", c.quietEmergency, new Runnable() {
            @Override
            public void run() {
                if (c.quietEmergency) {
                    ui.confirm("Silence emergencies in quiet hours?",
                            "Emergency squawks (7500, 7600, 7700) will also make no sound or vibration during quiet hours.",
                            "Silence them", new Runnable() {
                                @Override
                                public void run() {
                                    c.quietEmergency = false;
                                    saved();
                                }
                            });
                } else {
                    c.quietEmergency = true;
                    saved();
                }
            }
        }));
        ui.buttons(content, option("From " + clock(c.quietStartMin), false, new Runnable() {
            @Override
            public void run() {
                pickTime(c.quietStartMin, new Ui.IntValue() {
                    @Override
                    public void accept(int v) {
                        c.quietStartMin = v;
                        saved();
                    }
                });
            }
        }), option("Until " + clock(c.quietEndMin), false, new Runnable() {
            @Override
            public void run() {
                pickTime(c.quietEndMin, new Ui.IntValue() {
                    @Override
                    public void accept(int v) {
                        c.quietEndMin = v;
                        saved();
                    }
                });
            }
        }));
        ui.note(content, "During quiet hours alerts are still listed, saved and posted as silent notifications, "
                + "but make no tone or vibration." + (engine.quietNow() ? " Quiet hours are active now." : ""));

        ui.heading(content, "Saved alert history").setTag("section");
        ui.note(content, "Every alert is saved on the phone, so the list survives restarts.");
        ui.buttons(content, option("View", false, new Runnable() {
            @Override
            public void run() {
                showHistory();
            }
        }), option("Export CSV", false, new Runnable() {
            @Override
            public void run() {
                try {
                    offerFile("Alert history exported", engine.receiver.exportHistory());
                } catch (java.io.IOException e) {
                    toast("Export failed: " + e.getMessage());
                }
            }
        }), option("Clear", false, new Runnable() {
            @Override
            public void run() {
                ui.confirm("Clear saved history?", "This erases every saved alert from the phone.", "Clear",
                        new Runnable() {
                            @Override
                            public void run() {
                                engine.receiver.clearHistory();
                                toast("History cleared");
                            }
                        });
            }
        }));
    }

    private void showHistory() {
        final java.util.List<com.skywatch.atak.core.History.Entry> l = engine.receiver.history(200);
        if (l.isEmpty()) {
            showText("Saved alerts", "No saved alerts yet.");
            return;
        }
        String[] items = new String[l.size()];
        for (int i = 0; i < items.length; i++)
            items[i] = com.skywatch.atak.core.History.when(l.get(i).time) + "  " + l.get(i).title + "\n"
                    + l.get(i).text;
        ui.choose("Saved alerts (newest 200). Tap one to open its aircraft", items, new Ui.Index() {
            @Override
            public void accept(int i) {
                openAlertAircraft(l.get(i));
            }
        });
    }

    /** From an alert in the history list. */
    private void openAlertAircraft(com.skywatch.atak.core.History.Entry en) {
        int icao;
        try {
            icao = Integer.parseInt(en.hex.replace("~", "").trim(), 16);
        } catch (NumberFormatException e) {
            toast("That alert has no aircraft address");
            return;
        }
        openAlert(icao, en.time, en.title, en.text);
    }

    /** From an alert: the aircraft's screen if it is being received, else what the offline database knows. */
    private void openAlert(int icao, long time, String title, String text) {
        for (Engine.View v : engine.views)
            if (v.a.icao == icao) {
                openAircraft(icao);
                return;
            }
        databaseRecord(new Config.Watch(Config.WatchKind.HEX, new Aircraft(icao).hex()),
                "Alert " + com.skywatch.atak.core.History.when(time) + ": " + title + "\n" + text);
    }

    private void showText(String title, String text) {
        ScrollView sv = new ScrollView(ui.c);
        TextView t = new TextView(ui.c);
        t.setText(text);
        t.setTextSize(13);
        t.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        sv.addView(t);
        new AlertDialog.Builder(ui.c).setTitle(title).setView(sv).setPositiveButton("Close", null).show();
    }

    /** Tells the user where a file was saved and offers to send it through ATAK. */
    private void offerFile(String title, final java.io.File f) {
        new AlertDialog.Builder(ui.c).setTitle(title)
                .setMessage("Saved to " + f.getPath() + "\n\nYou can send it to teammates or other apps through ATAK.")
                .setPositiveButton("Send", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String err = engine.receiver.send(f);
                        if (err != null)
                            toast(err);
                    }
                }).setNegativeButton("Close", null).show();
    }

    private void askInt(String title, int current, final int lo, final int hi, final Ui.IntValue done) {
        ui.ask(title, String.valueOf(current), true, new Ui.Text() {
            @Override
            public void accept(String s) {
                done.accept(parse(s, 0, lo, hi));
            }
        });
    }

    // ------------------------------------------------------------ watchlist

    private void addWatch(final Config.Watch w) {
        String[] items = { "Category default", "Friendly", "Hostile", "Neutral", "Unknown" };
        ui.choose("Map symbol for " + w.value, items, new Ui.Index() {
            @Override
            public void accept(int i) {
                w.affiliation = i == 0 ? 0 : AFF[i - 1];
                engine.config.watches.add(0, w);
                saved();
                toast("Added to watchlist");
            }
        });
    }

    private void drawWatch() {
        ui.note(content, "Watched aircraft are always shown, listed first and included in every ring.");
        int waiting = 0;
        for (java.io.File w : engine.receiver.importCandidates())
            if (!w.getName().endsWith(".json"))
                waiting++;
        if (waiting > 0)
            ui.buttons(content, ui.pill(waiting + (waiting == 1 ? " package" : " packages") + " waiting. Tap to import",
                    true, new View.OnClickListener() {
                        @Override
                        public void onClick(View x) {
                            importList();
                        }
                    }));
        ui.buttons(content, ui.pill("Share...", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                shareDialog();
            }
        }), ui.pill("Import...", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                importList();
            }
        }));
        ui.buttons(content, ui.pill("Add entry", true, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                final Config.WatchKind[] kinds = Config.WatchKind.values();
                String[] names = new String[kinds.length];
                for (int i = 0; i < kinds.length; i++)
                    names[i] = kinds[i].title;
                ui.choose("Watch by", names, new Ui.Index() {
                    @Override
                    public void accept(final int k) {
                        ui.ask(kinds[k].title, "", false, new Ui.Text() {
                            @Override
                            public void accept(String s) {
                                if (s.length() > 0)
                                    addWatch(new Config.Watch(kinds[k], s));
                            }
                        });
                    }
                });
            }
        }), ui.pill("Search database", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                ui.ask("Tail number, hex, type or operator", "", false, new Ui.Text() {
                    @Override
                    public void accept(String s) {
                        search(s);
                    }
                });
            }
        }));
        ui.buttons(content, ui.pill("Look up a type", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                ui.ask("Type code or name (e.g. H60, Cessna)", "", false, new Ui.Text() {
                    @Override
                    public void accept(String s) {
                        lookup(s);
                    }
                });
            }
        }), ui.pill("New folder", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                ui.ask("Name for the new folder", "", false, new Ui.Text() {
                    @Override
                    public void accept(String s) {
                        if (s.trim().length() == 0)
                            return;
                        if (engine.config.folder(s.trim()) != null)
                            toast("There is already a folder with that name");
                        else {
                            engine.config.folderOrNew(s);
                            openFolders.add(s.trim().toLowerCase(Locale.US));
                            saved();
                        }
                    }
                });
            }
        }));
        ui.buttons(content, ui.pill(watchQuery.length() > 0 ? "Clear search" : "Search list", false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        if (watchQuery.length() > 0) {
                            watchQuery = "";
                            watchWords = com.skywatch.atak.core.Words.parse("");
                            draw();
                            return;
                        }
                        ui.ask("Search entries, details, database information and folders", "", false, new Ui.Text() {
                            @Override
                            public void accept(String s) {
                                watchQuery = s.trim();
                                watchWords = com.skywatch.atak.core.Words.parse(watchQuery);
                                draw();
                            }
                        });
                    }
                }), ui.pill(selecting ? "Done selecting" : "Select", selecting, new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        selecting = !selecting;
                        picked.clear();
                        draw();
                    }
                }));
        if (selecting) {
            ui.note(content, picked.size() + " selected. Tap entries to tick them.");
            ui.buttons(content, ui.pill("Tick all shown", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    for (Config.Watch w : engine.config.watches)
                        if (watchMatches(w) && (watchQuery.length() > 0 || w.folder.length() == 0
                                || openFolders.contains(w.folder.toLowerCase(Locale.US))))
                            picked.add(w);
                    draw();
                }
            }), ui.pill("Clear ticks", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    picked.clear();
                    draw();
                }
            }));
            ui.buttons(content, ui.pill("Move to folder", true, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    if (picked.isEmpty())
                        toast("Tick some entries first");
                    else
                        moveTo(new ArrayList<Config.Watch>(picked));
                }
            }), ui.pill("Delete", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    if (picked.isEmpty()) {
                        toast("Tick some entries first");
                        return;
                    }
                    ui.confirm("Delete " + picked.size() + " entries?", "They are removed from the watch list.",
                            "Delete", new Runnable() {
                                @Override
                                public void run() {
                                    engine.config.watches.removeAll(picked);
                                    picked.clear();
                                    saved();
                                }
                            });
                }
            }));
        }
        drawWatchEntries();
        ui.heading(content, "Aircraft notes (" + engine.receiver.notes.size() + ")").setTag("section");
        ui.note(content, "Add a note from an aircraft's detail screen. Tap one here to edit or remove it.");
        for (final String[] n : engine.receiver.notes.list()) {
            LinearLayout card = ui.card(content, 0xFF8FC4FF, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    editNote(n[0]);
                }
            });
            ui.text(card, n[0], 14, Color.WHITE, true);
            ui.note(card, n[1]);
        }
        collapseSections();
    }

    private String watchQuery = "";
    private com.skywatch.atak.core.Words.Query watchWords = com.skywatch.atak.core.Words.parse("");
    private boolean selecting;
    private final java.util.Set<Config.Watch> picked = new java.util.HashSet<Config.Watch>();
    private final java.util.Set<String> openFolders = new java.util.HashSet<String>();
    private int watchLimit = 150;

    private boolean watchMatches(Config.Watch w) {
        if (watchQuery.length() == 0)
            return true;
        return com.skywatch.atak.core.Words.matches(watchWords, w.value + " " + w.note + " " + w.folder + " "
                + w.kind.title + " " + ("-".equals(w.snap) ? "" : w.snap));
    }

    private void drawWatchEntries() {
        Config cfg = engine.config;
        if (cfg.watches.isEmpty()) {
            ui.note(content, "The watchlist is empty.");
            return;
        }
        if (watchQuery.length() > 0)
            ui.note(content, "Showing entries that match \"" + watchQuery + "\".");
        int[] budget = { watchLimit };
        boolean any = false;
        for (final Config.Folder f : new ArrayList<Config.Folder>(cfg.folders)) {
            List<Config.Watch> in = new ArrayList<Config.Watch>();
            int total = 0;
            for (Config.Watch w : cfg.watches)
                if (w.folder.equalsIgnoreCase(f.name)) {
                    total++;
                    if (watchMatches(w))
                        in.add(w);
                }
            if (watchQuery.length() > 0 && in.isEmpty())
                continue;
            any = true;
            final String key = f.name.toLowerCase(Locale.US);
            boolean open = watchQuery.length() > 0 || openFolders.contains(key);
            LinearLayout card = ui.card(content, f.alertsOff ? 0xFF555555 : 0xFFFFC107, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    if (!openFolders.remove(key))
                        openFolders.add(key);
                    draw();
                }
            });
            ui.text(card, (open ? "v  " : ">  ") + f.name + "  (" + total + ")", 15, Color.WHITE, true);
            ui.note(card, (f.affiliation == 0 ? "No symbol of its own" : "Symbol: " + affName(f.affiliation))
                    + (f.alertsOff ? " - alerts OFF" : ""));
            final List<Config.Watch> mine = in;
            if (selecting)
                ui.buttons(card, ui.pill("Tick these", false, new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        picked.addAll(mine);
                        draw();
                    }
                }));
            else
                ui.buttons(card, ui.pill("Folder settings", false, new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        manageFolder(f);
                    }
                }));
            if (open)
                for (Config.Watch w : in) {
                    if (budget[0]-- <= 0)
                        break;
                    drawWatchCard(w);
                }
        }
        List<Config.Watch> loose = new ArrayList<Config.Watch>();
        for (Config.Watch w : cfg.watches)
            if (w.folder.length() == 0 && watchMatches(w))
                loose.add(w);
        if (!loose.isEmpty()) {
            if (!cfg.folders.isEmpty() || any)
                ui.heading(content, "Not in a folder (" + loose.size() + ")").setTag("plain");
            for (Config.Watch w : loose) {
                if (budget[0]-- <= 0)
                    break;
                drawWatchCard(w);
            }
        } else if (!any && watchQuery.length() > 0)
            ui.note(content, "Nothing matches.");
        if (budget[0] < 0)
            ui.buttons(content, ui.pill("Show " + watchLimit + " more", true, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    watchLimit += 150;
                    draw();
                }
            }));
    }

    private void drawWatchCard(final Config.Watch w) {
        boolean ticked = picked.contains(w);
        LinearLayout card = ui.card(content, selecting && ticked ? 0xFF4CAF50 : w.enabled ? Ui.ACCENT : 0xFF555555,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        if (selecting) {
                            if (!picked.remove(w))
                                picked.add(w);
                            draw();
                        } else
                            editWatch(w);
                    }
                });
        ui.text(card, (selecting ? (ticked ? "[x]  " : "[  ]  ") : "") + w.value, 15, Color.WHITE, true);
        char own = w.affiliation;
        char fa = engine.config.watchAffiliation(w);
        ui.note(card, w.kind.title + " - " + (own == 0 && fa != 0 ? affName(fa) + " (folder)" : affName(own))
                + (engine.config.muted(w) ? " - folder alerts off" : w.detectAlert ? " - alert when detected" : "")
                + (w.enabled ? "" : " - OFF"));
        if (w.note.length() > 0)
            ui.text(card, w.note, 13, 0xFFFFD28A, false);
        if (w.snap.length() > 1)
            ui.note(card, w.snap);
        if (!selecting)
            ui.buttons(card, ui.pill("Details", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    watchDetails(w);
                }
            }), ui.pill("Edit", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    editWatch(w);
                }
            }), ui.pill("Folder", false, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    List<Config.Watch> one = new ArrayList<Config.Watch>();
                    one.add(w);
                    moveTo(one);
                }
            }));
    }

    /** Asks for a folder (or none, or a new one) and puts the entries in it. */
    private void moveTo(final List<Config.Watch> list) {
        final Config cfg = engine.config;
        final int n = cfg.folders.size();
        String[] items = new String[n + 2];
        items[0] = "Not in a folder";
        for (int i = 0; i < n; i++)
            items[i + 1] = cfg.folders.get(i).name;
        items[n + 1] = "New folder...";
        ui.choose("Move " + list.size() + (list.size() == 1 ? " entry" : " entries") + " to", items, new Ui.Index() {
            @Override
            public void accept(int i) {
                if (i == 0 || i <= n) {
                    String name = i == 0 ? "" : cfg.folders.get(i - 1).name;
                    for (Config.Watch w : list)
                        w.folder = name;
                    picked.clear();
                    if (name.length() > 0)
                        openFolders.add(name.toLowerCase(Locale.US));
                    saved();
                    return;
                }
                ui.ask("Name for the new folder", "", false, new Ui.Text() {
                    @Override
                    public void accept(String s) {
                        Config.Folder f = cfg.folderOrNew(s);
                        if (f == null)
                            return;
                        for (Config.Watch w : list)
                            w.folder = f.name;
                        picked.clear();
                        openFolders.add(f.name.toLowerCase(Locale.US));
                        saved();
                    }
                });
            }
        });
    }

    private void manageFolder(final Config.Folder f) {
        final Config cfg = engine.config;
        int count = 0;
        for (Config.Watch w : cfg.watches)
            if (w.folder.equalsIgnoreCase(f.name))
                count++;
        final int total = count;
        String[] items = { "Rename", "Symbol for the folder: " + affName(f.affiliation),
                f.alertsOff ? "Turn alerts on" : "Turn alerts off", "Delete the folder (entries stay on the list)" };
        ui.choose(f.name, items, new Ui.Index() {
            @Override
            public void accept(int i) {
                if (i == 0)
                    ui.ask("New name", f.name, false, new Ui.Text() {
                        @Override
                        public void accept(String s) {
                            s = s.trim();
                            if (s.length() == 0 || s.equals(f.name))
                                return;
                            Config.Folder other = cfg.folder(s);
                            if (other != null && other != f) {
                                toast("There is already a folder with that name");
                                return;
                            }
                            for (Config.Watch w : cfg.watches)
                                if (w.folder.equalsIgnoreCase(f.name))
                                    w.folder = s;
                            openFolders.remove(f.name.toLowerCase(Locale.US));
                            openFolders.add(s.toLowerCase(Locale.US));
                            f.name = s;
                            saved();
                        }
                    });
                else if (i == 1)
                    ui.choose("Symbol for " + f.name, new String[] { "Category default", "Friendly", "Hostile",
                            "Neutral", "Unknown" }, new Ui.Index() {
                                @Override
                                public void accept(int k) {
                                    f.affiliation = k == 0 ? 0 : AFF[k - 1];
                                    saved();
                                }
                            });
                else if (i == 2) {
                    if (f.alertsOff) {
                        f.alertsOff = false;
                        saved();
                    } else
                        ui.confirm("Turn off alerts for " + f.name + "?", "No detection, ring or approach alerts will "
                                + "sound for the " + total + " aircraft in this folder. They stay on the watch list "
                                + "and on the map. Emergency squawks are still reported.", "Turn off", new Runnable() {
                                    @Override
                                    public void run() {
                                        f.alertsOff = true;
                                        saved();
                                    }
                                });
                } else
                    ui.confirm("Delete the folder " + f.name + "?", "Its " + total + " entries stay on the watch list "
                            + "and become ungrouped.", "Delete folder", new Runnable() {
                                @Override
                                public void run() {
                                    for (Config.Watch w : cfg.watches)
                                        if (w.folder.equalsIgnoreCase(f.name))
                                            w.folder = "";
                                    cfg.folders.remove(f);
                                    saved();
                                }
                            });
            }
        });
    }

    private void editNote(final String hex) {
        ui.ask("Note for " + hex + " (empty removes it)", engine.receiver.notes.get(hex), false, new Ui.Text() {
            @Override
            public void accept(String s) {
                engine.receiver.setNote(hex, s);
                draw();
            }
        });
    }

    /** Sends or saves a package holding the watch list and/or the user's own pictures. */
    private void shareDialog() {
        LinearLayout l = ui.column();
        ui.note(l, "Makes one file with only what you tick: no settings, zones or centre point. Send it to "
                + "teammates on your TAK server, or save it as a file to carry to a device that is not connected.");
        final int pics = engine.ownPhotoCount();
        final CheckBox watch = check(l, "Watch list (" + engine.config.watches.size() + " entries)",
                !engine.config.watches.isEmpty());
        final CheckBox photos = check(l, "My photos (" + pics + ")", pics > 0);
        watch.setEnabled(!engine.config.watches.isEmpty());
        photos.setEnabled(pics > 0);
        final List<CheckBox> folderBoxes = new ArrayList<CheckBox>();
        final List<String> folderNames = new ArrayList<String>();
        final List<Integer> folderCounts = new ArrayList<Integer>();
        final List<View> folderViews = new ArrayList<View>();
        if (!engine.config.folders.isEmpty()) {
            folderViews.add(ui.text(l, "Folders to include (the notes go with the entries). "
                    + "They are used only while Watch list is ticked:", 12, Ui.DIM, false));
            int loose = 0;
            for (Config.Watch w : engine.config.watches)
                if (w.folder.length() == 0)
                    loose++;
            for (Config.Folder f : engine.config.folders) {
                int c = 0;
                for (Config.Watch w : engine.config.watches)
                    if (w.folder.equalsIgnoreCase(f.name))
                        c++;
                folderBoxes.add(check(l, f.name + " (" + c + ")", true));
                folderNames.add(f.name);
                folderCounts.add(Integer.valueOf(c));
            }
            if (loose > 0) {
                folderBoxes.add(check(l, "Not in a folder (" + loose + ")", true));
                folderNames.add("");
                folderCounts.add(Integer.valueOf(loose));
            }
        }
        if (folderBoxes.size() > 1) {
            LinearLayout bulk = ui.row();
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            gap.setMargins(0, ui.dp(4), ui.dp(8), ui.dp(4));
            bulk.addView(ui.pill("Tick all folders", false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    for (CheckBox cb : folderBoxes)
                        cb.setChecked(true);
                }
            }), gap);
            bulk.addView(ui.pill("Untick all", false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    for (CheckBox cb : folderBoxes)
                        cb.setChecked(false);
                }
            }), gap);
            l.addView(bulk, l.indexOfChild(folderViews.get(0)) + 1);
        }
        // The folder list can be long, so it scrolls; the summary and buttons stay pinned below it.
        int maxH = (int) (ui.c.getResources().getDisplayMetrics().heightPixels * 0.5f);
        l.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(280), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        ScrollView sv = new ScrollView(ui.c);
        sv.addView(l);
        LinearLayout outer = ui.column();
        outer.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                l.getMeasuredHeight() > maxH ? maxH : LinearLayout.LayoutParams.WRAP_CONTENT));
        final TextView summary = ui.text(outer, "", 14, 0xFFFFFFFF, true);
        summary.setPadding(0, ui.dp(10), 0, 0);
        final int totalEntries = engine.config.watches.size();
        final AlertDialog[] dlg = new AlertDialog[1];
        final Runnable refresh = new Runnable() {
            @Override
            public void run() {
                boolean wOn = watch.isChecked();
                int entries = 0;
                int folders = 0;
                for (int i = 0; i < folderBoxes.size(); i++) {
                    CheckBox cb = folderBoxes.get(i);
                    cb.setEnabled(wOn);
                    cb.setAlpha(wOn ? 1f : 0.35f);
                    if (wOn && cb.isChecked()) {
                        entries += folderCounts.get(i).intValue();
                        folders++;
                    }
                }
                for (int i = 0; i < folderViews.size(); i++)
                    folderViews.get(i).setAlpha(wOn ? 1f : 0.35f);
                if (wOn && folderBoxes.isEmpty())
                    entries = totalEntries;
                int ph = photos.isChecked() ? pics : 0;
                String t;
                if (!wOn && ph == 0)
                    t = "Nothing selected: tick the watch list, photos or both";
                else {
                    StringBuilder b = new StringBuilder("Will include: ");
                    if (wOn)
                        b.append(entries).append(" of ").append(totalEntries)
                                .append(totalEntries == 1 ? " watch entry" : " watch entries")
                                .append(folderBoxes.isEmpty() ? "" : " in " + folders + (folders == 1 ? " folder" : " folders"));
                    if (wOn && ph > 0)
                        b.append(" and ");
                    if (ph > 0)
                        b.append(ph).append(ph == 1 ? " photo" : " photos");
                    t = b.toString();
                }
                summary.setText(t);
                boolean ok = (wOn && entries > 0) || ph > 0;
                if (dlg[0] != null) {
                    dlg[0].getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(ok);
                    dlg[0].getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(ok);
                }
            }
        };
        CompoundButton.OnCheckedChangeListener changed = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                refresh.run();
            }
        };
        watch.setOnCheckedChangeListener(changed);
        photos.setOnCheckedChangeListener(changed);
        for (CheckBox cb : folderBoxes)
            cb.setOnCheckedChangeListener(changed);
        final java.util.concurrent.Callable<java.util.Set<String>> picks = new java.util.concurrent.Callable<java.util.Set<String>>() {
            @Override
            public java.util.Set<String> call() {
                if (folderBoxes.isEmpty() || !watch.isChecked())
                    return null;
                java.util.Set<String> s = new java.util.HashSet<String>();
                for (int i = 0; i < folderBoxes.size(); i++)
                    if (folderBoxes.get(i).isChecked())
                        s.add(folderNames.get(i));
                return s;
            }
        };
        dlg[0] = new AlertDialog.Builder(ui.c).setTitle("Share").setView(outer)
                .setPositiveButton("Send to teammates", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        makeShare(watch.isChecked(), photos.isChecked(), true, pick(picks));
                    }
                }).setNeutralButton("Save as file", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        makeShare(watch.isChecked(), photos.isChecked(), false, pick(picks));
                    }
                }).setNegativeButton("Cancel", null).create();
        dlg[0].show();
        refresh.run();
    }

    private static java.util.Set<String> pick(java.util.concurrent.Callable<java.util.Set<String>> c) {
        try {
            return c.call();
        } catch (Exception e) {
            return null;
        }
    }

    private void makeShare(final boolean watch, final boolean photos, final boolean send,
            final java.util.Set<String> folders) {
        if (watch && folders != null && folders.isEmpty() && !photos) {
            toast("Tick at least one folder");
            return;
        }
        if (!watch && !photos) {
            toast("Tick the watch list, photos or both");
            return;
        }
        toast("Preparing...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                java.io.File made = null;
                String error = null;
                try {
                    made = engine.createShare(watch, photos, folders);
                } catch (java.io.IOException e) {
                    error = Sources.brief(e);
                }
                final java.io.File f = made;
                final String failure = error;
                getMapView().post(new Runnable() {
                    @Override
                    public void run() {
                        if (f == null) {
                            toast("Could not make the package: " + failure);
                            return;
                        }
                        if (!send) {
                            offerFile("Package saved", f);
                            return;
                        }
                        String err = engine.receiver.send(f);
                        if (err != null)
                            toast(err);
                    }
                });
            }
        }, "SkyWatch-share").start();
    }

    private void importList() {
        final java.util.List<java.io.File> files = engine.receiver.importCandidates();
        String[] names = new String[files.size() + 1];
        for (int i = 0; i < files.size(); i++)
            names[i] = files.get(i).getName();
        names[files.size()] = "Browse for a file...";
        ui.choose(files.isEmpty() ? "Import (nothing waiting in " + engine.receiver.importFolder() + ")"
                : "Import which file?", names, new Ui.Index() {
                    @Override
                    public void accept(int i) {
                        if (i < files.size())
                            importFile(files.get(i));
                        else
                            browseImport();
                    }
                });
    }

    private void browseImport() {
        fileDialog("Choose a SkyWatch package or watch list", new com.atakmap.android.gui.ImportFileBrowserDialog.DialogDismissed() {
            @Override
            public void onFileSelected(java.io.File f) {
                if (f != null)
                    importFile(f);
            }

            @Override
            public void onDialogClosed() {
            }
        }, "zip", "swpack", "json");
    }

    /** A share package or a plain watch list file, asking how to bring it in. */
    private AlertDialog importDialog;

    private void importFile(final java.io.File f) {
        if (f.getName().toLowerCase(Locale.US).endsWith(".zip") || f.getName().toLowerCase(Locale.US).endsWith(".swpack")) {
            final com.skywatch.atak.core.SharePack.Info info = com.skywatch.atak.core.SharePack.inspect(f);
            if (info == null) {
                toast("That is not a SkyWatch package");
                return;
            }
            final com.skywatch.atak.core.WatchShare.Parsed list = info.watchJson == null ? null
                    : com.skywatch.atak.core.WatchShare.parseAll(info.watchJson);
            String what = (list != null ? list.entries.size() + " watch list entries"
                    + (list.folders.isEmpty() ? "" : " in " + list.folders.size()
                            + (list.folders.size() == 1 ? " folder" : " folders")) : "")
                    + (list != null && info.photos > 0 ? " and " : "")
                    + (info.photos > 0 ? info.photos + " photos" : "");
            if (what.length() == 0) {
                toast("That package is empty");
                return;
            }
            if (importDialog != null && importDialog.isShowing())
                return;      // already asking about a package
            AlertDialog.Builder b = new AlertDialog.Builder(ui.c).setTitle("Import " + f.getName())
                    .setMessage("This package holds " + what + ".\n\nPhotos are added to yours (a photo with the "
                            + "same name is replaced)." + (list != null
                                    ? "\n\nAdd and update adds the new entries and also updates ones you already have "
                                            + "(note, folder, symbol, alert); nothing of yours is deleted. Add new only "
                                            + "leaves entries you already have as they are."
                                            + (list.skipped > 0 ? "\n\n" + list.skipped + " entries cannot be used ("
                                                    + list.why + ")." : "")
                                    : ""))
                    .setNegativeButton("Cancel", null);
            if (list != null)
                b.setPositiveButton("Add and update", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        finishPackage(f, list, true);
                    }
                }).setNeutralButton("Add new only", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        finishPackage(f, list, false);
                    }
                });
            else
                b.setPositiveButton("Import", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        finishPackage(f, null, false);
                    }
                });
            importDialog = b.show();
            return;
        }
        new AlertDialog.Builder(ui.c).setTitle("Import " + f.getName())
                .setMessage("Add and update adds the new entries and also updates ones you already have (note, folder, "
                        + "symbol, alert); nothing of yours is deleted. Add new only leaves entries you already have "
                        + "as they are.")
                .setPositiveButton("Add and update", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        finishImport(f, true);
                    }
                }).setNeutralButton("Add new only", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        finishImport(f, false);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void finishPackage(final java.io.File f, final com.skywatch.atak.core.WatchShare.Parsed list, final boolean update) {
        toast("Importing...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int photos = engine.importSharePhotos(f);
                getMapView().post(new Runnable() {
                    @Override
                    public void run() {
                        String said = "";
                        if (list != null) {
                            said = (update ? com.skywatch.atak.core.WatchShare.mergeUpdate(engine.config, list)
                                    : com.skywatch.atak.core.WatchShare.merge(engine.config, list)).text()
                                    + " watch list entries";
                        }
                        if (photos < 0)
                            said += (said.length() > 0 ? ". " : "") + "The photos could not be imported";
                        else if (photos > 0)
                            said += (said.length() > 0 ? ", " : "Imported ") + photos + " photos";
                        toast(said);
                        new AlertDialog.Builder(ui.c).setTitle("Import finished").setMessage(said.length() == 0
                                ? "Nothing was imported." : said + ".").setPositiveButton("OK", null).show();
                        if (photos >= 0 && f.getParent() != null && f.getParent().equals(engine.receiver.importFolder()))
                            f.delete();
                        saved();
                    }
                });
            }
        }, "SkyWatch-import").start();
    }

    private void finishImport(java.io.File f, boolean update) {
        com.skywatch.atak.core.WatchShare.Result r = engine.receiver.importWatchlist(f, update);
        if (r == null) {
            toast("That is not a SkyWatch watchlist file");
            return;
        }
        new AlertDialog.Builder(ui.c).setTitle("Import finished").setMessage(r.text() + ".")
                .setPositiveButton("OK", null).show();
        saved();
    }

    private CheckBox check(LinearLayout l, String label, boolean value) {
        CheckBox b = new CheckBox(ui.c);
        b.setText(label);
        b.setChecked(value);
        l.addView(b);
        return b;
    }

    private void editWatch(final Config.Watch w) {
        LinearLayout l = ui.column();
        final EditText value = ui.field(l, w.kind.title, w.value, false);
        final EditText note = ui.field(l, "Details (optional): who uses it, why you watch it", w.note, false);
        final CheckBox on = check(l, "Enabled", w.enabled);
        final CheckBox detect = check(l, "Alert as soon as it is detected", w.detectAlert);
        final String[] folder = { w.folder };
        final TextView[] fb = new TextView[1];
        fb[0] = ui.pill("Folder: " + (folder[0].length() == 0 ? "none" : folder[0]), false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                final Config cfg = engine.config;
                final int n = cfg.folders.size();
                String[] items = new String[n + 1];
                items[0] = "Not in a folder";
                for (int i = 0; i < n; i++)
                    items[i + 1] = cfg.folders.get(i).name;
                ui.choose("Folder", items, new Ui.Index() {
                    @Override
                    public void accept(int i) {
                        folder[0] = i == 0 ? "" : cfg.folders.get(i - 1).name;
                        fb[0].setText("Folder: " + (folder[0].length() == 0 ? "none" : folder[0]));
                    }
                });
            }
        });
        l.addView(fb[0]);
        final char[] aff = { w.affiliation };
        final TextView[] b = new TextView[1];
        b[0] = ui.pill("Symbol: " + affName(aff[0]), false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                ui.choose("Map symbol", new String[] { "Category default", "Friendly", "Hostile", "Neutral", "Unknown" },
                        new Ui.Index() {
                            @Override
                            public void accept(int i) {
                                aff[0] = i == 0 ? 0 : AFF[i - 1];
                                b[0].setText("Symbol: " + affName(aff[0]));
                            }
                        });
            }
        });
        l.addView(b[0]);
        ui.form("Watch entry", l, new Runnable() {
            @Override
            public void run() {
                w.value = value.getText().toString().trim().toUpperCase(Locale.US);
                w.enabled = on.isChecked();
                w.detectAlert = detect.isChecked();
                w.affiliation = aff[0];
                String nt = note.getText().toString().trim();
                w.note = nt.length() > 500 ? nt.substring(0, 500) : nt;
                w.folder = folder[0];
                saved();
            }
        }, "Delete", new Runnable() {
            @Override
            public void run() {
                engine.config.watches.remove(w);
                saved();
            }
        });
    }

    private boolean searchBusy;

    private void search(final String q) {
        search(q, 40);
    }

    private void search(final String q, final int limit) {
        final AircraftDb db = engine.database();
        if (db == null) {
            toast(engine.dbStatus);
            return;
        }
        if (searchBusy)
            return;
        searchBusy = true;
        toast("Searching...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<AircraftDb.Record> found = new ArrayList<AircraftDb.Record>();
                String error = null;
                try {
                    found = db.search(q, limit);
                } catch (Exception e) {
                    error = Sources.brief(e);
                }
                final List<AircraftDb.Record> result = found;
                final String failure = error;
                getMapView().post(new Runnable() {
                    @Override
                    public void run() {
                        searchBusy = false;
                        showResults(result, failure, q, limit);
                    }
                });
            }
        }, "SkyWatch-search").start();
    }

    private void showResults(final List<AircraftDb.Record> found, String failure, final String q, final int limit) {
        if (failure != null || found.isEmpty()) {
            toast(failure != null ? "Search failed: " + failure : "Nothing found. Words can be in any order; "
                    + "try fewer words, or part of a name or registration");
            return;
        }
        final boolean more = found.size() >= limit;
        String[] items = new String[found.size() + (more ? 1 : 0)];
        for (int i = 0; i < found.size(); i++) {
            AircraftDb.Record r = found.get(i);
            Aircraft a = new Aircraft(r.icao);
            items[i] = (r.reg.length() > 0 ? r.reg : a.hex()) + "  " + r.type + "\n" + r.desc
                    + (r.operator.length() > 0 ? " - " + r.operator : "");
        }
        if (more)
            items[found.size()] = "Show more results...";
        ui.choose("Tap to add to the watchlist", items, new Ui.Index() {
            @Override
            public void accept(int i) {
                if (i >= found.size()) {
                    search(q, limit * 3);
                    return;
                }
                AircraftDb.Record r = found.get(i);
                addWatch(new Config.Watch(Config.WatchKind.HEX, new Aircraft(r.icao).hex()));
            }
        });
    }

    // ------------------------------------------------------------ zones

    private View.OnClickListener centre(final String mode) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                engine.config.centerMode = mode;
                engine.centerChanged();
                draw();
            }
        };
    }

    private void pin(double lat, double lon) {
        engine.config.fixedLat = lat;
        engine.config.fixedLon = lon;
        engine.config.centerMode = "FIXED";
        engine.centerChanged();
        draw();
    }

    private void endPick() {
        if (!picking)
            return;
        picking = false;
        getMapView().getMapEventDispatcher().popListeners();
        TextContainer.getInstance().closePrompt();
    }

    private void pickPoint() {
        if (picking) {
            endPick();
            draw();
            return;
        }
        picking = true;
        final MapEventDispatcher d = getMapView().getMapEventDispatcher();
        d.pushListeners();
        d.clearListeners(MapEvent.MAP_CLICK);
        d.clearListeners(MapEvent.ITEM_CLICK);
        TextContainer.getInstance().displayPrompt("SkyWatch: tap the new centre point");
        MapEventDispatcher.MapEventDispatchListener l = new MapEventDispatcher.MapEventDispatchListener() {
            @Override
            public void onMapEvent(MapEvent event) {
                if (!picking)
                    return;
                GeoPoint p = null;
                if (event.getItem() instanceof com.atakmap.android.maps.PointMapItem)
                    p = ((com.atakmap.android.maps.PointMapItem) event.getItem()).getPoint();
                else if (event.getPointF() != null)
                    p = getMapView().inverseWithElevation(event.getPointF().x, event.getPointF().y).get();
                endPick();
                if (p != null && p.isValid())
                    pin(p.getLatitude(), p.getLongitude());
            }
        };
        d.addMapEventListener(MapEvent.MAP_CLICK, l);
        d.addMapEventListener(MapEvent.ITEM_CLICK, l);
        draw();
    }

    private void drawZones() {
        final Config c = engine.config;
        ui.heading(content, "Centre of the rings and searched area").setTag("section");
        ui.buttons(content, ui.pill("My position", "SELF".equals(c.centerMode), centre("SELF")),
                ui.pill("Follow map centre", "MAP".equals(c.centerMode), centre("MAP")));
        ui.buttons(content, ui.pill("Pin map centre", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                GeoPoint p = getMapView().getCenterPoint().get();
                pin(p.getLatitude(), p.getLongitude());
            }
        }), ui.pill(picking ? "Cancel tap" : "Tap a point", picking, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                pickPoint();
            }
        }), ui.pill("Type lat, lon", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                ui.ask("Latitude, longitude (decimal)",
                        Double.isNaN(c.fixedLat) ? "" : c.fixedLat + ", " + c.fixedLon, false, new Ui.Text() {
                            @Override
                            public void accept(String s) {
                                String[] p = s.split("[ ,;]+");
                                try {
                                    double lat = Double.parseDouble(p[0]), lon = Double.parseDouble(p[1]);
                                    if (Math.abs(lat) > 90 || Math.abs(lon) > 180)
                                        throw new NumberFormatException();
                                    pin(lat, lon);
                                } catch (RuntimeException e) {
                                    toast("Could not read that position");
                                }
                            }
                        });
            }
        }));
        if ("FIXED".equals(c.centerMode))
            ui.note(content, String.format(Locale.US, "Pinned at %.5f, %.5f", c.fixedLat, c.fixedLon));

        ui.heading(content, "Geofence rings").setTag("section");
        for (final Config.Ring r : c.rings) {
            LinearLayout card = ui.card(content, r.color, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    editRing(r, false);
                }
            });
            ui.text(card, r.name + "  " + c.distance(r.radiusM) + (r.enabled ? "" : "  (off)"), 15, Color.WHITE, true);
            ui.note(card, r.pattern.describe() + (r.maxAltFt > 0 ? ", below " + r.maxAltFt + " ft" : ", any altitude")
                    + (r.watchOnly ? ", watchlist only" : r.only.isEmpty() ? ", per category settings"
                            : ", " + r.only.size() + " chosen categories"));
        }
        ui.buttons(content, ui.pill("Add ring", true, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                editRing(new Config.Ring("Ring " + (c.rings.size() + 1), 20, 0xFF03A9F4,
                        new Config.Pattern(1, 300, 200, false)), true);
            }
        }));

        ui.heading(content, "Approach warning").setTag("section");
        ui.note(content, "Warns when an aircraft's track, turn or autopilot heading will bring it within "
                + c.distance(c.approachRadiusM) + " in the next " + c.approachHorizonSec / 60.0 + " minutes. "
                + c.approachPattern.describe());
        ui.buttons(content, ui.pill(c.approachEnabled ? "On" : "Off", c.approachEnabled, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                if (!c.approachEnabled) {
                    c.approachEnabled = true;
                    saved();
                    return;
                }
                ui.confirm("Turn off approach warnings?",
                        "No approach alerts, vibration or approach lines until you turn them back on.",
                        "Turn off", new Runnable() {
                            @Override
                            public void run() {
                                c.approachEnabled = false;
                                saved();
                            }
                        });
            }
        }), ui.pill("Distance and time", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                LinearLayout l = ui.column();
                final EditText r = ui.field(l, "Warn if it will pass within (" + c.units.toLowerCase(Locale.US) + ")",
                        String.format(Locale.US, "%.1f", c.approachRadiusM / c.unitMeters()), true);
                final EditText t = ui.field(l, "Look ahead (minutes, 0.5 to 30)",
                        String.valueOf(c.approachHorizonSec / 60.0), true);
                ui.form("Approach warning", l, new Runnable() {
                    @Override
                    public void run() {
                        c.approachRadiusM = Math.max(100, Ui.number(r, 3) * c.unitMeters());
                        c.approachHorizonSec = (int) Math.max(30, Math.min(1800, Ui.number(t, 5) * 60));
                        saved();
                    }
                }, null, null);
            }
        }), ui.pill("Vibration", false, patternEditor("Approach vibration", c.approachPattern)));

        ui.buttons(content, number("Keep approach line (min)", c.approachHoldMin, new Ui.Text() {
            @Override
            public void accept(String s) {
                c.approachHoldMin = parse(s, c.approachHoldMin, 0, 240);
                if (c.approachHoldMin == 0)
                    engine.clearApproachLines();
                saved();
            }
        }));

        ui.heading(content, "Following beyond the detection range").setTag("section");
        ui.buttons(content, option("Follow after approach alert", c.followAuto, new Runnable() {
            @Override
            public void run() {
                c.followAuto = !c.followAuto;
                saved();
            }
        }), option("Stop at destination", c.followToDestination, new Runnable() {
            @Override
            public void run() {
                c.followToDestination = !c.followToDestination;
                saved();
            }
        }));
        ui.buttons(content, number("Follow limit (NM beyond range)", c.followMaxNm, new Ui.Text() {
            @Override
            public void accept(String s) {
                c.followMaxNm = parse(s, c.followMaxNm, 10, 500);
                saved();
            }
        }));
        ui.note(content, "An aircraft you follow, or that raised an approach alert, stays on the map after it leaves "
                + "the search range, up to the limit above (or to its destination if route lookup knows it). You are "
                + "notified when the signal is lost or following ends. Online tracking asks the feed for these aircraft "
                + "directly, one extra request per poll while any is outside the range, so it counts against the "
                + "request limit. Receivers cannot follow beyond their own range.");

        ui.heading(content, "Stand-off add-on").setTag("section");
        ui.note(content, engine.addonActive()
                ? "An add-on is connected (" + engine.addonCount() + " aircraft with a stand-off distance)."
                : "No add-on detected. The setting below can only be changed while an add-on is connected.");
        ui.buttons(content, option(c.standoffBasis == 1 ? "Alerts use: stand-off distance" : "Alerts use: the aircraft",
                c.standoffBasis == 1, new Runnable() {
                    @Override
                    public void run() {
                        if (!engine.addonActive()) {
                            toast("No stand-off add-on detected");
                            return;
                        }
                        c.standoffBasis = c.standoffBasis == 1 ? 0 : 1;
                        saved();
                    }
                }));
        ui.note(content, "With stand-off distance selected, ring alerts, the approach prediction and its countdown "
                + "treat an aircraft as inside as soon as its reported stand-off distance reaches the ring or the "
                + "approach area. Aircraft the add-on says nothing about are unaffected.");

        ui.heading(content, "Other alert patterns").setTag("section");
        ui.buttons(content, ui.pill("Detected", false, patternEditor("Watchlist / detection", c.detectPattern)),
                ui.pill("Emergency squawk", false, patternEditor("Emergency squawk", c.emergencyPattern)));
        collapseSections();
    }

    /** Fields for a vibration pattern; the returned runnable copies them into the target. */
    private Runnable patternFields(LinearLayout l, final Config.Pattern p) {
        final EditText n = ui.field(l, "Number of vibrations (0 to 10)", String.valueOf(p.pulses), true);
        final EditText on = ui.field(l, "Length of each (ms, 50 to 3000)", String.valueOf(p.onMs), true);
        final EditText off = ui.field(l, "Gap between (ms, 50 to 3000)", String.valueOf(p.offMs), true);
        final CheckBox sound = check(l, "Also play a tone", p.sound);
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                p.pulses = (int) Math.max(0, Math.min(10, Ui.number(n, p.pulses)));
                p.onMs = (int) Math.max(50, Math.min(3000, Ui.number(on, p.onMs)));
                p.offMs = (int) Math.max(50, Math.min(3000, Ui.number(off, p.offMs)));
                p.sound = sound.isChecked();
            }
        };
        l.addView(ui.pill("Test", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                Config.Pattern t = new Config.Pattern((int) Math.max(0, Math.min(10, Ui.number(n, 1))),
                        (int) Math.max(50, Math.min(3000, Ui.number(on, 300))),
                        (int) Math.max(50, Math.min(3000, Ui.number(off, 200))), sound.isChecked());
                engine.alerter.setRespectDnd(engine.config.respectDnd);
                engine.alerter.play(t, 1000);
            }
        }));
        return apply;
    }

    private View.OnClickListener patternEditor(final String title, final Config.Pattern p) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                LinearLayout l = ui.column();
                final Runnable apply = patternFields(l, p);
                ui.form(title, l, new Runnable() {
                    @Override
                    public void run() {
                        apply.run();
                        saved();
                    }
                }, null, null);
            }
        };
    }

    private void editRing(final Config.Ring r, final boolean isNew) {
        final Config c = engine.config;
        LinearLayout l = ui.column();
        final EditText name = ui.field(l, "Name", r.name, false);
        final EditText radius = ui.field(l, "Radius (" + c.units.toLowerCase(Locale.US) + ")",
                String.format(Locale.US, "%.2f", r.radiusM / c.unitMeters()), true);
        final EditText alt = ui.field(l, "Only below this altitude in feet MSL (0 = any)",
                String.valueOf(r.maxAltFt), true);
        final EditText cool = ui.field(l, "Seconds before the same aircraft can alert here again (0 = 60)",
                String.valueOf(r.cooldownSec), true);
        final CheckBox on = check(l, "Enabled", r.enabled);
        final CheckBox watch = check(l, "Watchlist aircraft only", r.watchOnly);
        final CheckBox exit = check(l, "Also alert on leaving", r.exitAlert);
        final List<Category> only = new ArrayList<Category>(r.only);
        final int[] color = { r.color };
        l.addView(ui.pill("Choose categories (none = per category settings)", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                final Category[] all = Category.values();
                String[] names = new String[all.length];
                boolean[] sel = new boolean[all.length];
                for (int i = 0; i < all.length; i++) {
                    names[i] = all[i].title;
                    sel[i] = only.contains(all[i]);
                }
                ui.multi("Categories for this ring", names, sel, new Ui.Done() {
                    @Override
                    public void accept(boolean[] checked) {
                        only.clear();
                        for (int i = 0; i < all.length; i++)
                            if (checked[i])
                                only.add(all[i]);
                    }
                });
            }
        }));
        l.addView(ui.pill("Ring colour", false, new View.OnClickListener() {
            @Override
            public void onClick(final View button) {
                ui.choose("Ring colour", COLOR_NAMES, new Ui.Index() {
                    @Override
                    public void accept(int i) {
                        color[0] = RING_COLORS[i];
                        ((TextView) button).setText("Ring colour: " + COLOR_NAMES[i]);
                    }
                });
            }
        }));
        ui.heading(l, "Vibration for this ring");
        // edit a copy so that Cancel leaves the ring untouched
        final Config.Pattern copy = new Config.Pattern(r.pattern.pulses, r.pattern.onMs, r.pattern.offMs,
                r.pattern.sound);
        final Runnable apply = patternFields(l, copy);
        ui.form(isNew ? "New ring" : "Edit ring", l, new Runnable() {
            @Override
            public void run() {
                apply.run();
                r.name = name.getText().toString().trim();
                r.radiusM = Math.max(100, Math.min(250 * Geo.NM, Ui.number(radius, 5) * c.unitMeters()));
                r.maxAltFt = (int) Math.max(0, Ui.number(alt, 0));
                r.cooldownSec = (int) Math.max(0, Math.min(3600, Ui.number(cool, 0)));
                r.enabled = on.isChecked();
                r.watchOnly = watch.isChecked();
                r.exitAlert = exit.isChecked();
                r.only.clear();
                r.only.addAll(only);
                r.color = color[0];
                r.pattern = copy;
                if (isNew)
                    c.rings.add(r);
                saved();
            }
        }, isNew ? null : "Delete", new Runnable() {
            @Override
            public void run() {
                ui.confirm("Delete ring?", "This removes the ring \"" + r.name + "\" (" + c.distance(r.radiusM)
                        + ") and its alert settings.", "Delete", new Runnable() {
                            @Override
                            public void run() {
                                c.rings.remove(r);
                                saved();
                            }
                        });
            }
        });
    }

    // ------------------------------------------------------------ categories

    private void drawTypes() {
        ui.note(content, "Choose the map symbol and alerts for each kind of aircraft. Blue pills are on.");
        for (final Category k : Category.values()) {
            final Config.Rule r = engine.config.rule(k);
            LinearLayout card = ui.card(content, k.color, null);
            ui.text(card, k.title, 15, Color.WHITE, true);
            ui.buttons(card, ui.pill("Symbol: " + affName(r.affiliation), true, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    ui.choose("Symbol for " + k.title, AFF_NAMES, new Ui.Index() {
                        @Override
                        public void accept(int i) {
                            r.affiliation = AFF[i];
                            saved();
                        }
                    });
                }
            }), ui.pill("Show", r.show, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    r.show = !r.show;
                    saved();
                }
            }));
            ui.buttons(card, ui.pill("Ring alerts", r.ringAlert, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    r.ringAlert = !r.ringAlert;
                    saved();
                }
            }), ui.pill("Approach", r.approachAlert, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    r.approachAlert = !r.approachAlert;
                    saved();
                }
            }), ui.pill("On detect", r.detectAlert, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    r.detectAlert = !r.detectAlert;
                    saved();
                }
            }));
        }
    }

    private void lookup(String q) {
        final com.skywatch.atak.core.Words.Query words = com.skywatch.atak.core.Words.parse(q);
        final String compactQ = com.skywatch.atak.core.Words.compact(q);
        if (compactQ.length() == 0) {
            toast("Type a code or name, such as H60 or Cessna");
            return;
        }
        final List<TypeTable.Info> found = new ArrayList<TypeTable.Info>();
        final java.util.Map<TypeTable.Info, Integer> score = new java.util.HashMap<TypeTable.Info, Integer>();
        for (TypeTable.Info i : engine.types.all().values()) {
            String code = com.skywatch.atak.core.Words.compact(i.code);
            String name = com.skywatch.atak.core.Words.compact(i.name);
            int s = 0;
            if (code.equals(compactQ))
                s = 100;
            else if (name.equals(compactQ))
                s = 90;
            else if (code.startsWith(compactQ) && compactQ.length() >= 2)
                s = 70;
            else if (name.startsWith(compactQ))
                s = 60;
            else if (com.skywatch.atak.core.Words.matches(words, i.code + " " + i.name))
                s = 50;
            else if (com.skywatch.atak.core.Words.matches(words, i.role))
                s = 30;
            if (s > 0) {
                found.add(i);
                score.put(i, s);
            }
        }
        boolean guess = false;
        if (found.isEmpty()) {
            // nothing matches: offer the closest codes and names
            final java.util.Map<TypeTable.Info, Integer> dist = new java.util.HashMap<TypeTable.Info, Integer>();
            for (TypeTable.Info i : engine.types.all().values()) {
                int d = Math.min(com.skywatch.atak.core.Words.distance(compactQ,
                        com.skywatch.atak.core.Words.compact(i.code)), com.skywatch.atak.core.Words.distance(compactQ,
                                com.skywatch.atak.core.Words.compact(i.name)));
                if (d <= Math.max(2, compactQ.length() / 3)) {
                    found.add(i);
                    dist.put(i, d);
                }
            }
            if (found.isEmpty()) {
                toast("No reference entry matches. Try part of the name, or the type code");
                return;
            }
            java.util.Collections.sort(found, new java.util.Comparator<TypeTable.Info>() {
                @Override
                public int compare(TypeTable.Info a, TypeTable.Info b) {
                    return dist.get(a) - dist.get(b);
                }
            });
            guess = true;
        } else
            java.util.Collections.sort(found, new java.util.Comparator<TypeTable.Info>() {
                @Override
                public int compare(TypeTable.Info a, TypeTable.Info b) {
                    int d = score.get(b) - score.get(a);
                    return d != 0 ? d : a.name.compareTo(b.name);
                }
            });
        final List<TypeTable.Info> shown = found.size() > 60 ? found.subList(0, 60) : found;
        String[] names = new String[shown.size()];
        for (int i = 0; i < names.length; i++)
            names[i] = shown.get(i).code + "  " + shown.get(i).name;
        ui.choose(guess ? "No exact match. Did you mean..." : "Types", names, new Ui.Index() {
            @Override
            public void accept(int i) {
                showType(shown.get(i).code, shown.get(i));
            }
        });
    }

    /** The type reference page, or a bare page for a type that has no reference entry. */
    private void showType(final String code, final TypeTable.Info t) {
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        body.setBackgroundColor(Ui.BG);
        engine.photos.addTo(ui, body, code);
        ui.text(body, t != null ? t.summary() + "\n\nApproximate figures."
                : "There is no reference entry for " + code + ", but you can add a picture of this type.", 14,
                Color.WHITE, false);
        android.widget.ScrollView page = new android.widget.ScrollView(ui.c);
        page.addView(body);
        final boolean mine = engine.photos.has(false, code);
        AlertDialog.Builder b = new AlertDialog.Builder(ui.c).setTitle(code).setView(page)
                .setPositiveButton("Watch this type", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        addWatch(new Config.Watch(Config.WatchKind.TYPE, code));
                    }
                }).setNeutralButton(mine ? "Change photo" : "Add photo",
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                pickPhoto(false, code, code);
                            }
                        }).setNegativeButton("Close", null);
        b.show();
    }

    // ------------------------------------------------------------ watch details and photos

    /** Opens the aircraft, type or database record behind a watch entry. */
    private void watchDetails(final Config.Watch w) {
        final Config.Watch probe = new Config.Watch(w.kind, w.value);     // matches even if the entry is switched off
        final List<Engine.View> live = new ArrayList<Engine.View>();
        for (Engine.View v : engine.views)
            if (probe.matches(v.a))
                live.add(v);
        if (w.kind == Config.WatchKind.TYPE && live.isEmpty()) {
            if (w.note.length() > 0)
                toast(w.note);
            showType(w.value, engine.types.all().get(w.value));
            return;
        }
        if (live.size() == 1) {
            openAircraft(live.get(0).a.icao);
            return;
        }
        if (live.size() > 1) {
            String[] names = new String[live.size()];
            for (int i = 0; i < names.length; i++)
                names[i] = live.get(i).a.label() + (live.get(i).a.typeCode.length() > 0 ? "  " + live.get(i).a.typeCode : "");
            ui.choose(live.size() + " matching aircraft", names, new Ui.Index() {
                @Override
                public void accept(int i) {
                    openAircraft(live.get(i).a.icao);
                }
            });
            return;
        }
        if (w.kind == Config.WatchKind.HEX || w.kind == Config.WatchKind.TAIL) {
            databaseRecord(w, w.note.length() > 0 ? "Watch list note: " + w.note : null);
            return;
        }
        toast("No matching aircraft is being received right now");
    }

    private void openAircraft(int icao) {
        tab = 0;
        detail = icao;
        manualSection = -1;
        engine.select(icao);
        draw();
        scroll.scrollTo(0, 0);
    }

    /** An aircraft that is not being received: show what the offline database knows, or say it knows nothing. */
    private boolean recordBusy;
    private AlertDialog recordDialog;

    private void databaseRecord(final Config.Watch w, final String intro) {
        final AircraftDb db = engine.database();
        if (recordBusy || (recordDialog != null && recordDialog.isShowing()))
            return;          // already looking this up, or already showing it
        recordBusy = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                AircraftDb.Record found = null;
                int icao = -1;
                try {
                    if (w.kind == Config.WatchKind.HEX) {
                        icao = Integer.parseInt(w.value.replace("~", ""), 16);
                        if (db != null)
                            found = db.lookup(icao);
                    } else if (db != null)
                        for (AircraftDb.Record r : db.search(w.value, 10))
                            if (r.reg.replace("-", "").equalsIgnoreCase(w.value.replace("-", ""))) {
                                found = r;
                                break;
                            }
                } catch (Exception e) {
                    found = null;
                }
                final AircraftDb.Record rec = found;
                final int id = icao;
                getMapView().post(new Runnable() {
                    @Override
                    public void run() {
                        recordBusy = false;
                        if (rec != null)
                            showRecord(rec, intro, null);
                        else if (id >= 0)
                            showRecord(blankRecord(id), intro, db == null
                                    ? "There is no offline aircraft database on this phone yet (Setup > Offline aircraft database)."
                                    : "This aircraft is not in the offline database.");
                        else
                            toast(db == null ? "Not being received now, and there is no offline database"
                                    : "Not being received now, and not in the offline database");
                    }
                });
            }
        }, "SkyWatch-record").start();
    }

    private static AircraftDb.Record blankRecord(int icao) {
        AircraftDb.Record r = new AircraftDb.Record();
        r.icao = icao;
        r.reg = "";
        r.type = "";
        r.desc = "";
        r.operator = "";
        return r;
    }

    private void showRecord(final AircraftDb.Record r, String intro, String unknown) {
        Aircraft a = new Aircraft(r.icao);
        final String name = r.reg.length() > 0 ? r.reg : a.hex();
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        body.setBackgroundColor(Ui.BG);
        engine.photos.addTo(ui, body, r.type, r.reg, a.hex());
        StringBuilder t = new StringBuilder();
        if (intro != null && intro.length() > 0)
            t.append(intro).append("\n\n");
        t.append(unknown != null ? "Not being received right now. " + unknown
                : "Not being received right now. From the offline database:").append("\n\n");
        t.append("Hex address: ").append(a.hex());
        if (r.reg.length() > 0)
            t.append("\nRegistration: ").append(r.reg);
        if (r.type.length() > 0)
            t.append("\nType: ").append(r.type);
        if (r.desc.length() > 0)
            t.append("\nDescription: ").append(r.desc);
        if (r.operator.length() > 0)
            t.append("\nOperator: ").append(r.operator);
        ui.text(body, t.toString(), 14, Color.WHITE, false);
        android.widget.ScrollView page = new android.widget.ScrollView(ui.c);
        page.addView(body);
        final String key = TypePhotos.aircraftKey(r.reg, a.hex());
        recordDialog = new AlertDialog.Builder(ui.c).setTitle(name).setView(page)
                .setPositiveButton(engine.photos.hasAircraft(r.reg, a.hex()) ? "Change photo" : "Add photo",
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                pickPhoto(true, key, name);
                            }
                        }).setNeutralButton("Watch", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                addWatch(r.reg.length() > 0 ? new Config.Watch(Config.WatchKind.TAIL, r.reg)
                                        : new Config.Watch(Config.WatchKind.HEX, new Aircraft(r.icao).hex()));
                            }
                        }).setNegativeButton("Close", null).show();
    }

    /**
     * ATAK's file browser. It is asked to use Android's own file provider when this ATAK has that option, which
     * lists recent downloads that a plain folder listing misses on newer Android versions. Looked up at run
     * time so an ATAK without the option still works.
     */
    private void fileDialog(String title, com.atakmap.android.gui.ImportFileBrowserDialog.DialogDismissed done,
            String... extensions) {
        com.atakmap.android.gui.ImportFileBrowserDialog d = new com.atakmap.android.gui.ImportFileBrowserDialog(ui.c)
                .setTitle(title).setExtensionTypes(extensions).setOnDismissListener(done);
        try {
            d.getClass().getMethod("setUseProvider", boolean.class).invoke(d, Boolean.TRUE);
        } catch (Throwable t) {
            // not available in this ATAK: the ordinary folder browser is used
        }
        d.show();
    }

    private void chooseBackup() {
        fileDialog("Choose a SkyWatch backup", new com.atakmap.android.gui.ImportFileBrowserDialog.DialogDismissed() {
            @Override
            public void onFileSelected(final java.io.File f) {
                if (f == null)
                    return;
                String bad = com.skywatch.atak.core.Backup.check(f);
                if (bad != null) {
                    toast(bad);
                    return;
                }
                ui.confirm("Restore this backup?", "This replaces your current settings, zones, watch list "
                        + "and notes with the ones in the backup. Pictures in the backup are added, and "
                        + "replace pictures with the same name. Your database and recordings are not touched.",
                        "Restore", new Runnable() {
                            @Override
                            public void run() {
                                restoreBackup(f);
                            }
                        });
            }

            @Override
            public void onDialogClosed() {
            }
        }, "zip");
    }

    private void restoreBackup(final java.io.File f) {
        toast("Restoring...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String problem = engine.restoreBackupFiles(f);
                getMapView().post(new Runnable() {
                    @Override
                    public void run() {
                        if (problem != null) {
                            toast(problem);
                            return;
                        }
                        engine.applyRestored();
                        toast("Backup restored");
                        draw();
                    }
                });
            }
        }, "SkyWatch-restore").start();
    }

    /** Lets the user choose a picture on the phone with ATAK's file browser and files it under a key. */
    private void pickPhoto(final boolean aircraft, final String key, final String name) {
        if (key == null) {
            toast("This aircraft has no registration or address to file a picture under");
            return;
        }
        fileDialog("Choose a picture for " + name, new com.atakmap.android.gui.ImportFileBrowserDialog.DialogDismissed() {
            @Override
            public void onFileSelected(final java.io.File f) {
                if (f == null)
                    return;
                ui.ask("Credit to show under the photo (optional)", "", false, new Ui.Text() {
                    @Override
                    public void accept(final String credit) {
                        savePhoto(f, aircraft, key, credit);
                    }
                });
            }

            @Override
            public void onDialogClosed() {
            }
        }, "jpg", "jpeg", "jpe", "jfif", "png", "webp");
    }

    private void savePhoto(final java.io.File f, final boolean aircraft, final String key, final String credit) {
        toast("Saving the picture...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String problem = engine.photos.save(f, aircraft, key, credit);
                getMapView().post(new Runnable() {
                    @Override
                    public void run() {
                        toast(problem == null ? "Picture saved" : problem);
                        draw();
                    }
                });
            }
        }, "SkyWatch-photo").start();
    }

    // ------------------------------------------------------------ setup

    private TextView option(String label, boolean on, final Runnable r) {
        return ui.pill(label, on, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                r.run();
            }
        });
    }

    private TextView gainButton(final Config c) {
        return option("Gain: " + (c.gainDb < 0 ? "auto" : c.gainDb + " dB"), false, new Runnable() {
            @Override
            public void run() {
                ui.ask("Gain in dB (-1 = automatic, up to 49.6)", String.valueOf(c.gainDb), true, new Ui.Text() {
                    @Override
                    public void accept(String s) {
                        try {
                            c.gainDb = Math.max(-1, Math.min(49.6, Double.parseDouble(s)));
                            sourcesChanged();
                            if ("RTLTCP".equals(c.local))
                                toast("Restart the driver if the gain does not change");
                        } catch (NumberFormatException e) {
                            toast("Not a number");
                        }
                    }
                });
            }
        });
    }

    private TextView local(String label, final String mode, final int port) {
        return option(label, mode.equals(engine.config.local), new Runnable() {
            @Override
            public void run() {
                engine.config.local = mode;
                if (port > 0)
                    engine.config.port = port;
                if ("RTLTCP".equals(mode))
                    engine.config.host = "127.0.0.1";
                sourcesChanged();
            }
        });
    }

    private TextView provider(String label, final String p) {
        return option(label, p.equals(engine.config.provider), new Runnable() {
            @Override
            public void run() {
                engine.config.provider = p;
                sourcesChanged();
            }
        });
    }

    private TextView units(String label, final String u) {
        return option(label, u.equals(engine.config.units), new Runnable() {
            @Override
            public void run() {
                engine.config.units = u;
                saved();
            }
        });
    }

    private TextView number(final String label, final double value, final Ui.Text apply) {
        return option(label, false, new Runnable() {
            @Override
            public void run() {
                ui.ask(label, String.valueOf(value), true, apply);
            }
        });
    }

    private static int parse(String s, int fallback, int lo, int hi) {
        try {
            return (int) Math.max(lo, Math.min(hi, Math.round(Double.parseDouble(s))));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void drawSetup() {
        final Config c = engine.config;
        liveStatus = ui.text(content, statusText(), 12, Ui.DIM, false);
        ui.buttons(content, option(c.running ? "Tracking ON" : "Tracking OFF", c.running, new Runnable() {
            @Override
            public void run() {
                c.running = !c.running;
                sourcesChanged();
            }
        }));

        ui.heading(content, "Online (adsb.fi / adsb.lol, no key, unfiltered)").setTag("section");
        ui.buttons(content, option(c.online ? "Online ON" : "Online OFF", c.online, new Runnable() {
            @Override
            public void run() {
                if (c.online) {
                    c.online = false;
                    sourcesChanged();
                } else {
                    enableOnline();
                }
            }
        }), provider("Auto", "AUTO"), provider("adsb.fi", "FI"), provider("adsb.lol", "LOL"));
        final int suggested = Limits.suggestedPollSec(c.provider);
        ui.buttons(content, option("Poll: " + c.pollSec + " s (suggested " + suggested + " s)", false,
                new Runnable() {
                    @Override
                    public void run() {
                        ui.ask("Poll seconds, 2 to 300 (suggested " + suggested + ")", String.valueOf(c.pollSec),
                                true, new Ui.Text() {
                                    @Override
                                    public void accept(String s) {
                                        c.pollSec = parse(s, c.pollSec, 2, 300);
                                        sourcesChanged();
                                    }
                                });
                    }
                }), number("Search radius nm", c.queryNm, new Ui.Text() {
            @Override
            public void accept(String s) {
                c.queryNm = parse(s, c.queryNm, 1, 250);
                saved();
            }
        }));
        if (c.pollSec != suggested)
            ui.buttons(content, option("Use suggested " + suggested + " s", false, new Runnable() {
                @Override
                public void run() {
                    c.pollSec = suggested;
                    sourcesChanged();
                }
            }));
        ui.note(content, "Every " + c.pollSec + " s, radius " + Math.round(engine.queryRadiusNm())
                + " nm. Your centre point, rounded to about 1 km, is sent to the service.");
        ui.text(content, Limits.advice(c.provider, c.pollSec), 12, 0xFFFFCC80, false);
        ui.buttons(content, option("Airline route lookup " + (c.routeLookup ? "ON" : "OFF"), c.routeLookup,
                new Runnable() {
                    @Override
                    public void run() {
                        if (c.routeLookup) {
                            c.routeLookup = false;
                            sourcesChanged();
                        } else {
                            enableRoutes();
                        }
                    }
                }));
        ui.note(content, "Sends airline-style callsigns to adsbdb.com to find the scheduled destination. "
                + "Military and police flights normally have none. Airline approach alerts also need Approach "
                + "switched on for Airline / cargo under Setup > Aircraft types.");

        ui.heading(content, "Local source (dongle or receiver)").setTag("section");
        ui.buttons(content, local("None", "OFF", 0), local("USB dongle", "USB", 0),
                local("RTL-SDR (driver app)", "RTLTCP", 1234));
        ui.buttons(content, local("GDL90", "GDL90", 4000), local("Beast", "BEAST", 30005), local("AVR", "AVR", 30002),
                local("SBS", "SBS", 30003), local("JSON", "JSON", 0));
        if ("USB".equals(c.local)) {
            ui.note(content, "Plug an RTL-SDR dongle (FlightAware Pro Stick, Nooelec NESDR, RTL-SDR Blog and "
                    + "similar) into the phone with an OTG adapter, with the antenna attached. SkyWatch reads it "
                    + "directly; Android asks you to allow USB access the first time. 1090 MHz only.");
            ui.buttons(content, gainButton(c), number("Frequency correction (ppm)", c.ppm, new Ui.Text() {
                @Override
                public void accept(String s) {
                    c.ppm = parse(s, c.ppm, -300, 300);
                    sourcesChanged();
                }
            }), option("Dongle AGC " + (c.rtlAgc ? "ON" : "OFF"), c.rtlAgc, new Runnable() {
                @Override
                public void run() {
                    c.rtlAgc = !c.rtlAgc;
                    sourcesChanged();
                }
            }));
            ui.note(content, "Start with automatic gain. If you see few aircraft, try 40 to 49.6 dB; if "
                    + "strong nearby aircraft appear garbled, try less. Leave AGC off unless advised. Changes restart "
                    + "the dongle.");
        }
        if ("RTLTCP".equals(c.local)) {
            ui.note(content, "For a dongle on this phone: install \"Rtl-sdr driver\", plug in the dongle and "
                    + "antenna, then press Start driver.");
            ui.buttons(content, option("Start driver", true, new Runnable() {
                @Override
                public void run() {
                    toast(engine.launchSdrDriver());
                }
            }), gainButton(c));
        }
        if ("JSON".equals(c.local)) {
            ui.buttons(content, option("Address: " + (c.jsonUrl.length() == 0 ? "not set" : c.jsonUrl), false,
                    new Runnable() {
                        @Override
                        public void run() {
                            ui.ask("aircraft.json address",
                                    c.jsonUrl.length() == 0 ? "http://192.168.1.10/tar1090/data/aircraft.json"
                                            : c.jsonUrl,
                                    false, new Ui.Text() {
                                        @Override
                                        public void accept(String s) {
                                            c.jsonUrl = s;
                                            sourcesChanged();
                                        }
                                    });
                        }
                    }));
        } else if (!"OFF".equals(c.local) && !"USB".equals(c.local)) {
            ui.buttons(content, option("Host: " + c.host, false, new Runnable() {
                @Override
                public void run() {
                    ui.ask("Receiver host or IP address", c.host, false, new Ui.Text() {
                        @Override
                        public void accept(String s) {
                            c.host = s;
                            sourcesChanged();
                        }
                    });
                }
            }), number("Port", c.port, new Ui.Text() {
                @Override
                public void accept(String s) {
                    c.port = parse(s, c.port, 1, 65535);
                    sourcesChanged();
                }
            }));
            ui.note(content, "Port " + c.port + ("GDL90".equals(c.local) ? " (UDP; the host is not used)" : ""));
        }

        ui.heading(content, "Display").setTag("section");
        ui.buttons(content, units("Nautical miles", "NM"), units("Miles", "MI"), units("Km", "KM"));
        ui.buttons(content, option("Rings", c.showRings, new Runnable() {
            @Override
            public void run() {
                c.showRings = !c.showRings;
                saved();
            }
        }), option(!c.showTrails ? "Trails OFF" : c.trailsAll ? "Trails: all" : "Trails: watched/tapped", c.showTrails, new Runnable() {
            @Override
            public void run() {
                // all, then watched/selected, then off
                if (!c.showTrails) {
                    c.showTrails = true;
                    c.trailsAll = true;
                } else if (c.trailsAll) {
                    c.trailsAll = false;
                } else {
                    c.showTrails = false;
                }
                saved();
            }
        }), option(c.approachInfo == 0 ? "Approach info OFF" : c.approachInfo == 1 ? "Approach info: zoomed in"
                : "Approach info: always", c.approachInfo != 0, new Runnable() {
            @Override
            public void run() {
                c.approachInfo = (c.approachInfo + 2) % 3;     // always, zoomed in, off
                saved();
            }
        }), option("Ground aircraft", c.groundAircraft, new Runnable() {
            @Override
            public void run() {
                c.groundAircraft = !c.groundAircraft;
                saved();
            }
        }));

        ui.buttons(content, option("Show from: " + (c.altMinFt > 0 ? c.altMinFt + " ft" : "any altitude"), c.altMinFt > 0,
                new Runnable() {
                    @Override
                    public void run() {
                        askInt("Show only aircraft at or above this altitude in feet (0 = no limit)", c.altMinFt, 0,
                                100000, new Ui.IntValue() {
                                    @Override
                                    public void accept(int v) {
                                        c.altMinFt = v;
                                        saved();
                                    }
                                });
                    }
                }), option("Show up to: " + (c.altMaxFt > 0 ? c.altMaxFt + " ft" : "any altitude"), c.altMaxFt > 0,
                        new Runnable() {
                            @Override
                            public void run() {
                                askInt("Show only aircraft at or below this altitude in feet (0 = no limit)", c.altMaxFt,
                                        0, 100000, new Ui.IntValue() {
                                            @Override
                                            public void accept(int v) {
                                                c.altMaxFt = v;
                                                saved();
                                            }
                                        });
                            }
                        }));
        ui.note(content, "The altitude filter hides aircraft outside these limits. Watched aircraft, emergencies and "
                + "aircraft that do not report an altitude always stay.");
        ui.slider(content, "Ring opacity", "%", 10, 100, c.ringOpacity, new Ui.IntValue() {
            @Override
            public void accept(int v) {
                c.ringOpacity = v;
                saved();
            }
        });

        ui.buttons(content, option("Highlight ring size: " + new String[] { "small", "medium", "large", "extra large" }[c.highlightSize],
                false, new Runnable() {
                    @Override
                    public void run() {
                        c.highlightSize = (c.highlightSize + 1) % 4;
                        saved();
                    }
                }));
        ui.note(content, "Size of the rings that Show on map draws around an aircraft. Tap to cycle.");

        ui.buttons(content, option("Show lost aircraft: " + com.skywatch.atak.core.LostTracker.MODE_NAMES[c.lostMode], false,
                new Runnable() {
                    @Override
                    public void run() {
                        c.lostMode = (c.lostMode + 1) % com.skywatch.atak.core.LostTracker.MODE_NAMES.length;
                        saved();
                    }
                }));
        ui.note(content, "When an aircraft is no longer received, keep its symbol (in grey) at the last known position. "
                + "Choose which aircraft: none, watched, those that raised an approach alert, both, or all shown. Tap to cycle.");
        ui.buttons(content, option("Keep lost aircraft: " + lostTime(c.lostMinutes), false, new Runnable() {
            @Override
            public void run() {
                final int[] m = com.skywatch.atak.core.LostTracker.MINUTES;
                String[] names = new String[m.length];
                for (int i = 0; i < m.length; i++)
                    names[i] = lostTime(m[i]);
                ui.choose("Keep lost aircraft on the map", names, new Ui.Index() {
                    @Override
                    public void accept(int i) {
                        c.lostMinutes = m[i];
                        saved();
                    }
                });
            }
        }), option("Clear lost now (" + engine.lostCount() + ")", false, new Runnable() {
            @Override
            public void run() {
                engine.clearLost();
                draw();
            }
        }));

        ui.heading(content, "Aircraft types (symbols and alerts)").setTag("section");
        drawTypes();

        ui.heading(content, "Offline aircraft database").setTag("section");
        ui.note(content, engine.dbStatus);
        ui.buttons(content, option("Download update", false, new Runnable() {
            @Override
            public void run() {
                downloadDatabase();
            }
        }), option("Import files", false, new Runnable() {
            @Override
            public void run() {
                engine.importDatabase();
                draw();
            }
        }), option("Refresh status", false, new Runnable() {
            @Override
            public void run() {
                draw();
            }
        }));
        ui.note(content, "Data: tar1090-db (Mictronics database), plane-alert-db by SDR-Enthusiasts (ODbL), "
                + "live data from adsb.fi (personal, non-commercial use) and adsb.lol (ODbL). "
                + "Not for navigation or flight safety.");

        ui.heading(content, "Backup and restore").setTag("section");
        ui.note(content, "A backup is one zip file holding your settings (including the watch list and zones), your "
                + "notes on aircraft and the pictures you added. It does not include the aircraft database, "
                + "recordings or alert history. It also holds your pinned centre point and receiver addresses, so "
                + "keep it private.");
        ui.buttons(content, option("Create backup", false, new Runnable() {
            @Override
            public void run() {
                try {
                    offerFile("Backup saved", engine.createBackup());
                } catch (java.io.IOException e) {
                    toast("Backup failed: " + Sources.brief(e));
                }
            }
        }), option("Restore from backup", false, new Runnable() {
            @Override
            public void run() {
                chooseBackup();
            }
        }));

        ui.heading(content, "Keeping reception running").setTag("section");
        ui.text(content, engine.keepAlive.report(), 12, Ui.DIM, false);
        ui.buttons(content, option("Keep CPU awake " + (c.keepAwake ? "ON" : "OFF"), c.keepAwake, new Runnable() {
            @Override
            public void run() {
                c.keepAwake = !c.keepAwake;
                engine.applyLocks();
                saved();
            }
        }), option("ATAK battery setting", false, new Runnable() {
            @Override
            public void run() {
                toast(engine.keepAlive.requestExemption());
            }
        }), option("Optimised apps list", false, new Runnable() {
            @Override
            public void run() {
                toast(engine.keepAlive.openBatterySettings());
            }
        }));
        ui.note(content, "If ATAK still stops: on Samsung, Xiaomi, Huawei, OnePlus and similar phones also set ATAK's "
                + "battery use to Unrestricted, turn off \"put unused apps to sleep\" and allow auto-start, and pin ATAK in the "
                + "recent-apps list. Heat is a common cause in a vehicle; keep the phone out of direct sun, "
                + "charging on a good cable. The notes above show how Android last ended ATAK.");

        ui.heading(content, "About and updates").setTag("section");
        ui.note(content, "SkyWatch " + Sources.VERSION + ". " + Engine.PROJECT_URL);
        if (engine.updateStatus.length() > 0)
            ui.text(content, engine.updateStatus, 13, Color.WHITE, false);
        ui.buttons(content, option("Check for updates", false, new Runnable() {
            @Override
            public void run() {
                checkUpdate();
            }
        }), option("Refresh result", false, new Runnable() {
            @Override
            public void run() {
                draw();
            }
        }), option("Open page", false, new Runnable() {
            @Override
            public void run() {
                String link = engine.updateLink.length() > 0 ? engine.updateLink : Engine.PROJECT_URL;
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    engine.mapView.getContext().startActivity(i);
                } catch (RuntimeException e) {
                    toast("No app can open " + link);
                }
            }
        }));
        ui.note(content, "The check only tells you; install new versions through your usual TAK.gov route.");
        collapseSections();
    }

    /**
     * Turns every heading in the Setup tab into a section that opens and closes when tapped: the views that follow
     * a heading, up to the next heading, are moved into one container that is shown or hidden.
     */
    private void collapseSections() {
        List<View> all = new ArrayList<View>();
        for (int i = 0; i < content.getChildCount(); i++)
            all.add(content.getChildAt(i));
        LinearLayout body = null;
        for (View v : all) {
            if (v instanceof TextView && v.getTag() != null && "section".equals(v.getTag())) {
                body = makeSection((TextView) v);
                continue;
            }
            if (body != null) {
                content.removeView(v);
                body.addView(v);
            }
        }
    }

    private LinearLayout makeSection(final TextView head) {
        final String title = head.getText().toString();
        final LinearLayout body = new LinearLayout(head.getContext());
        body.setOrientation(LinearLayout.VERTICAL);
        final boolean[] on = { openSections.contains(title) };
        head.setText((on[0] ? "\u25BE " : "\u25B8 ") + title);
        body.setVisibility(on[0] ? View.VISIBLE : View.GONE);
        head.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                on[0] = !on[0];
                if (on[0])
                    openSections.add(title);
                else
                    openSections.remove(title);
                head.setText((on[0] ? "\u25BE " : "\u25B8 ") + title);
                body.setVisibility(on[0] ? View.VISIBLE : View.GONE);
            }
        });
        int at = content.indexOfChild(head);
        content.addView(body, at + 1);
        return body;
    }

    // ------------------------------------------------------------ receiver

    private void plotChanged() {
        engine.save();
        engine.receiver.refresh();
        draw();
    }

    private void drawReceiver() {
        final Config c = engine.config;
        final Receiver rx = engine.receiver;
        ui.heading(content, "Receiver health").setTag("section");
        healthView = ui.text(content, rx.health(System.currentTimeMillis()), 13, Color.WHITE, false);
        ui.note(content, "Counts only what your own receiver hears. Online data is listed separately.");

        ui.heading(content, "Range plot").setTag("section");
        ui.note(content, "Shows how far your receiver hears in each direction. Green: heard out to the farthest "
                + "contact. Grey: nothing heard. Orange: the terrain allows more than was heard, although there was "
                + "plenty of traffic (look at the antenna, cable or interference). Yellow outline: what terrain and "
                + "the radio horizon allow at the chosen altitude.");
        ui.buttons(content, option(c.plotShow ? "Show on map ON" : "Show on map OFF", c.plotShow, new Runnable() {
            @Override
            public void run() {
                c.plotShow = !c.plotShow;
                plotChanged();
            }
        }), option(c.plotTerrain ? "Terrain check ON" : "Terrain check OFF", c.plotTerrain, new Runnable() {
            @Override
            public void run() {
                c.plotTerrain = !c.plotTerrain;
                plotChanged();
            }
        }));
        final int bands = RangePlotBands.COUNT;
        final TextView altLabel = ui.text(content, "Altitude: " + altName(c), 13, Color.WHITE, false);
        android.widget.SeekBar bar = new android.widget.SeekBar(ui.c);
        bar.setMax(bands - 1);
        bar.setProgress(c.plotBand < 0 ? bands - 1 : c.plotBand);
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                altLabel.setText("Altitude: " + com.skywatch.atak.core.RangePlot.label(p, c.plotBandOnly));
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar b) {
                c.plotBand = b.getProgress();
                plotChanged();
            }
        });
        content.addView(bar);
        ui.buttons(content, option(c.plotBandOnly ? "This band only" : "Everything up to it", c.plotBandOnly,
                new Runnable() {
                    @Override
                    public void run() {
                        c.plotBandOnly = !c.plotBandOnly;
                        plotChanged();
                    }
                }), option("Forget: " + (c.plotFadeDays == 0 ? "never" : "after " + c.plotFadeDays + " days"),
                        c.plotFadeDays > 0, new Runnable() {
                            @Override
                            public void run() {
                                int[] steps = { 0, 7, 30, 90 };
                                int at = 0;
                                for (int i = 0; i < steps.length; i++)
                                    if (steps[i] == c.plotFadeDays)
                                        at = i;
                                c.plotFadeDays = steps[(at + 1) % steps.length];
                                plotChanged();
                            }
                        }));
        ui.slider(content, "Plot opacity", "%", 10, 100, c.plotOpacity, new Ui.IntValue() {
            @Override
            public void accept(int v) {
                c.plotOpacity = v;
                engine.save();
                rx.refresh();
            }
        });
        ui.note(content, rx.terrainStatus() + " The terrain check uses the altitude band's upper limit (40,000 ft "
                + "for all altitudes). It knows terrain only, not buildings or trees.");
        ui.buttons(content, option("Recalculate terrain", false, new Runnable() {
            @Override
            public void run() {
                rx.recomputeTerrainNow();
                draw();
            }
        }), option("Reset plot", false, new Runnable() {
            @Override
            public void run() {
                ui.confirm("Reset the range plot?", "This erases every saved range record.", "Reset", new Runnable() {
                    @Override
                    public void run() {
                        rx.resetPlot();
                        draw();
                    }
                });
            }
        }));

        ui.heading(content, "Receiver position").setTag("section");
        ui.note(content, "The plot is measured from the receiver. With the phone as the receiver, use Phone "
                + "position while parked. If the receiver is somewhere else, or you are moving, set a fixed position.");
        ui.buttons(content, option("Phone position", "PHONE".equals(c.rxMode), new Runnable() {
            @Override
            public void run() {
                c.rxMode = "PHONE";
                plotChanged();
            }
        }), option("Fixed position", "FIXED".equals(c.rxMode), new Runnable() {
            @Override
            public void run() {
                if (Double.isNaN(c.rxLat)) {
                    double[] p = rx.phone();
                    if (p == null) {
                        toast("The phone position is not known yet");
                        return;
                    }
                    c.rxLat = p[0];
                    c.rxLon = p[1];
                }
                c.rxMode = "FIXED";
                plotChanged();
            }
        }));
        ui.buttons(content, option("Use my position now", false, new Runnable() {
            @Override
            public void run() {
                double[] p = rx.phone();
                if (p == null) {
                    toast("The phone position is not known yet");
                    return;
                }
                c.rxLat = p[0];
                c.rxLon = p[1];
                c.rxMode = "FIXED";
                plotChanged();
            }
        }), option("Antenna: " + c.antennaM + " m above ground", false, new Runnable() {
            @Override
            public void run() {
                askInt("Antenna height above the ground in metres (0 to 500)", c.antennaM, 0, 500,
                        new Ui.IntValue() {
                            @Override
                            public void accept(int v) {
                                c.antennaM = v;
                                plotChanged();
                            }
                        });
            }
        }));
        double[] at = rx.position();
        ui.note(content, "Receiver position: " + (at == null ? "not known yet" : String.format(Locale.US,
                "%.5f, %.5f", at[0], at[1])));

        ui.heading(content, "Recording and replay").setTag("section");
        ui.note(content, "Recording saves aircraft positions to a file on the phone. A replay plays one back on the "
                + "map and through the alerts, which is useful for training and for checking your zones. Live tracking "
                + "pauses during a replay.");
        if (rx.replaying()) {
            replayView = ui.text(content, rx.replayStatus(), 13, Color.WHITE, false);
            ui.buttons(content, option(rx.replayPaused() ? "Resume" : "Pause", false, new Runnable() {
                @Override
                public void run() {
                    rx.pauseReplay(!rx.replayPaused());
                    draw();
                }
            }), option("Speed " + rx.replaySpeed() + "x", false, new Runnable() {
                @Override
                public void run() {
                    int s = rx.replaySpeed();
                    rx.setSpeed(s >= 8 ? 1 : s * 2);
                    draw();
                }
            }), option("Stop replay", true, new Runnable() {
                @Override
                public void run() {
                    rx.stopReplay();
                    draw();
                }
            }));
        } else {
            ui.buttons(content, option(c.recording ? "Recording ON" : "Recording OFF", c.recording, new Runnable() {
                @Override
                public void run() {
                    c.recording = !c.recording;
                    saved();
                }
            }));
        }
        if (rx.recordStatus.length() > 0)
            ui.note(content, rx.recordStatus);
        for (final java.io.File f : rx.recordings()) {
            LinearLayout card = ui.card(content, 0xFF8FC4FF, null);
            ui.text(card, f.getName(), 13, Color.WHITE, true);
            ui.note(card, (f.length() / 1024) + " KB");
            ui.buttons(card, option("Replay", false, new Runnable() {
                @Override
                public void run() {
                    ui.confirm("Start replay?", "Live tracking pauses until the replay ends or you stop it.",
                            "Replay", new Runnable() {
                                @Override
                                public void run() {
                                    rx.startReplay(f);
                                    draw();
                                }
                            });
                }
            }), option("KML", false, new Runnable() {
                @Override
                public void run() {
                    try {
                        offerFile("KML exported", rx.exportRecordingKml(f));
                    } catch (java.io.IOException e) {
                        toast(e.getMessage());
                    }
                }
            }), option("Send CSV", false, new Runnable() {
                @Override
                public void run() {
                    String err = rx.send(f);
                    if (err != null)
                        toast(err);
                }
            }), option("Delete", false, new Runnable() {
                @Override
                public void run() {
                    ui.confirm("Delete recording?", f.getName(), "Delete", new Runnable() {
                        @Override
                        public void run() {
                            rx.deleteRecording(f);
                            draw();
                        }
                    });
                }
            }));
        }

        ui.heading(content, "Export aircraft now").setTag("section");
        ui.note(content, "Saves the aircraft on the map right now, with the position, altitude and speed of each.");
        ui.buttons(content, option("CSV file", false, new Runnable() {
            @Override
            public void run() {
                exportNow(false);
            }
        }), option("KML file", false, new Runnable() {
            @Override
            public void run() {
                exportNow(true);
            }
        }));
        collapseSections();
    }

    private void exportNow(boolean kml) {
        try {
            offerFile(kml ? "KML exported" : "CSV exported", engine.receiver.exportAircraftNow(engine.views, kml));
        } catch (java.io.IOException e) {
            toast(e.getMessage());
        }
    }

    private static String altName(Config c) {
        return com.skywatch.atak.core.RangePlot.label(c.plotBand, c.plotBandOnly);
    }

    /** The altitude slider has one position for each band, and one more for all altitudes. */
    private static final class RangePlotBands {
        static final int COUNT = com.skywatch.atak.core.RangePlot.BANDS;
    }

    // ------------------------------------------------------------ manual

    private void drawManual() {
        String all = engine.manual();
        List<String> titles = new ArrayList<String>();
        List<String> bodies = new ArrayList<String>();
        StringBuilder b = null;
        for (String line : all.split("\n")) {
            if (line.startsWith("# ")) {
                if (b != null)
                    bodies.add(b.toString().trim());
                titles.add(line.substring(2).trim());
                b = new StringBuilder();
            } else if (b != null) {
                b.append(line).append('\n');
            }
        }
        if (b != null)
            bodies.add(b.toString().trim());
        if (manualSection < 0 || manualSection >= titles.size()) {
            ui.heading(content, "SkyWatch manual");
            ui.note(content, "Works offline. Tap a section.");
            for (int i = 0; i < titles.size(); i++) {
                final int n = i;
                ui.buttons(content, ui.pill(titles.get(i), false, new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        manualSection = n;
                        draw();
                        scroll.scrollTo(0, 0);
                    }
                }));
            }
            return;
        }
        final int at = manualSection;
        ui.buttons(content, ui.pill("< Contents", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                manualSection = -1;
                draw();
                scroll.scrollTo(0, 0);
            }
        }), ui.pill(at > 0 ? "< " + titles.get(at - 1) : "", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                if (at > 0) {
                    manualSection = at - 1;
                    draw();
                    scroll.scrollTo(0, 0);
                }
            }
        }), ui.pill(at < titles.size() - 1 ? titles.get(at + 1) + " >" : "", false, new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                if (at < titles.size() - 1) {
                    manualSection = at + 1;
                    draw();
                    scroll.scrollTo(0, 0);
                }
            }
        }));
        ui.heading(content, titles.get(at));
        ui.text(content, bodies.get(at), 14, Color.WHITE, false);
    }
}
