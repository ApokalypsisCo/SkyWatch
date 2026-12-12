package com.skywatch.atak;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** Builds views in code with the ATAK activity context, so that dialogs and keyboards work. */
final class Ui {
    static final int BG = 0xFF15191D, CARD = 0xFF232A31, ACCENT = 0xFF2E7DD1, DIM = 0xFFA7B1BB;

    interface Text {
        void accept(String s);
    }

    interface Index {
        void accept(int i);
    }

    interface Done {
        void accept(boolean[] checked);
    }

    interface Agreed {
        void accept(boolean doNotShowAgain);
    }

    final Context c;

    Ui(Context c) {
        this.c = c;
    }

    int dp(int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private GradientDrawable round(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(6));
        return d;
    }

    LinearLayout card(LinearLayout parent, int stripe, View.OnClickListener click) {
        LinearLayout outer = row();
        outer.setBackground(round(CARD));
        if (stripe != 0) {
            View s = new View(c);
            s.setBackgroundColor(stripe);
            outer.addView(s, new LinearLayout.LayoutParams(dp(5), ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout inner = column();
        inner.setPadding(dp(10), dp(8), dp(10), dp(8));
        outer.addView(inner, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (click != null)
            outer.setOnClickListener(click);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(3), 0, dp(3));
        parent.addView(outer, p);
        return inner;
    }

    TextView text(LinearLayout parent, String s, int sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold)
            t.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(t);
        return t;
    }

    TextView heading(LinearLayout parent, String s) {
        TextView t = text(parent, s, 15, 0xFF8FC4FF, true);
        t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    void note(LinearLayout parent, String s) {
        text(parent, s, 12, DIM, false);
    }

    TextView pill(String s, boolean on, View.OnClickListener click) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(13);
        t.setTextColor(Color.WHITE);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        t.setBackground(round(on ? ACCENT : 0xFF3A444E));
        t.setOnClickListener(click);
        return t;
    }

    /** A labelled slider; onDone is called with the value when the finger is lifted. */
    void slider(LinearLayout parent, final String label, final String unit, int min, final int max, int value,
            final Ui.IntValue onDone) {
        final int lo = min;
        final TextView t = text(parent, label + ": " + value + unit, 13, Color.WHITE, false);
        SeekBar s = new SeekBar(c);
        s.setMax(max - lo);
        s.setProgress(value - lo);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                t.setText(label + ": " + (progress + lo) + unit);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                onDone.accept(bar.getProgress() + lo);
            }
        });
        parent.addView(s);
    }

    interface IntValue {
        void accept(int v);
    }

    /** A row of equally wide buttons. */
    void buttons(LinearLayout parent, TextView... pills) {
        LinearLayout r = row();
        for (TextView p : pills) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            r.addView(p, lp);
        }
        parent.addView(r);
    }

    EditText field(LinearLayout parent, String label, String value, boolean number) {
        note(parent, label);
        EditText e = new EditText(c);
        e.setSingleLine(true);
        e.setText(value);
        if (number)
            e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                    | InputType.TYPE_NUMBER_FLAG_SIGNED);
        else
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        parent.addView(e);
        return e;
    }

    void confirm(String title, String message, String yes, final Runnable ok) {
        new AlertDialog.Builder(c).setTitle(title).setMessage(message)
                .setPositiveButton(yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ok.run();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    /** A warning that must be agreed to, with a "Do not show again" box. */
    void consent(String title, String warning, final Agreed ok) {
        consent(title, warning, "I agree", ok);
    }

    void consent(String title, String warning, String yes, final Agreed ok) {
        LinearLayout l = column();
        l.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView t = new TextView(c);
        t.setText(warning);
        t.setTextSize(14);
        l.addView(t);
        final CheckBox box = new CheckBox(c);
        box.setText("Do not show again");
        l.addView(box);
        ScrollView s = new ScrollView(c);
        s.addView(l);
        new AlertDialog.Builder(c).setTitle(title).setView(s)
                .setPositiveButton(yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ok.accept(box.isChecked());
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    /** A question with a "Do not show again" box that is remembered whichever button is pressed. */
    void advise(String title, String message, String yes, String no, final Agreed onYes, final Agreed onNo) {
        LinearLayout l = column();
        l.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView t = new TextView(c);
        t.setText(message);
        t.setTextSize(14);
        l.addView(t);
        final CheckBox box = new CheckBox(c);
        box.setText("Do not show again");
        l.addView(box);
        ScrollView s = new ScrollView(c);
        s.addView(l);
        new AlertDialog.Builder(c).setTitle(title).setView(s)
                .setPositiveButton(yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        onYes.accept(box.isChecked());
                    }
                }).setNegativeButton(no, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        onNo.accept(box.isChecked());
                    }
                }).show();
    }

    void ask(String title, String value, boolean number, final Text ok) {
        LinearLayout l = column();
        l.setPadding(dp(16), dp(4), dp(16), 0);
        final EditText e = field(l, "", value, number);
        new AlertDialog.Builder(c).setTitle(title).setView(l)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ok.accept(e.getText().toString().trim());
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    void choose(String title, String[] items, final Index ok) {
        new AlertDialog.Builder(c).setTitle(title).setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                ok.accept(w);
            }
        }).setNegativeButton("Cancel", null).show();
    }

    void multi(String title, String[] items, final boolean[] checked, final Done ok) {
        new AlertDialog.Builder(c).setTitle(title)
                .setMultiChoiceItems(items, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w, boolean v) {
                        checked[w] = v;
                    }
                }).setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ok.accept(checked);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    AlertDialog form(String title, LinearLayout content, final Runnable save, String extra, final Runnable onExtra) {
        content.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView s = new ScrollView(c);
        s.addView(content);
        AlertDialog.Builder b = new AlertDialog.Builder(c).setTitle(title).setView(s)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        save.run();
                    }
                }).setNegativeButton("Cancel", null);
        if (extra != null)
            b.setNeutralButton(extra, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    onExtra.run();
                }
            });
        return b.show();
    }

    static double number(EditText e, double fallback) {
        try {
            return Double.parseDouble(e.getText().toString().trim().replace(',', '.'));
        } catch (NumberFormatException x) {
            return fallback;
        }
    }
}
