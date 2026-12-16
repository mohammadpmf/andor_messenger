package app.andor.sms;

import android.graphics.Color;

final class Appearance {
    record Palette(String label, int paper, int surface, int ink, int muted, int accent, int tint,
                   int outline, int onAccent, int disabled, int danger, boolean dark) {}

    // Keep saved theme indices stable when adding themes.
    static final Palette[] PALETTES = {
            light("سبز", 0xfff3f8f6, 0xff18332e, 0xff4a665e, 0xff006857, 0xffdcefe8, 0xffd0e3db),
            light("آبی", 0xfff2f6fc, 0xff172844, 0xff4c5c71, 0xff1d5698, 0xffdce9fa, 0xffd5e0ee),
            light("بنفش", 0xfffaf5fc, 0xff362041, 0xff695575, 0xff763992, 0xffefdef6, 0xffe6d8ec),
            light("خاکی", 0xfffaf7f0, 0xff38281c, 0xff6c5a48, 0xff82521e, 0xfff1e4cc, 0xffe8ddcb),
            light("نارنجی", 0xfffff6ef, 0xff3d2416, 0xff6c5143, 0xffa14112, 0xffffe6d5, 0xffefd6c7),
            light("یاسی", 0xfff9f6ff, 0xff302644, 0xff625a75, 0xff6a4aa2, 0xffece3fa, 0xffe4d9f0),
            light("فیروزه‌ای", 0xffeef9fa, 0xff15353a, 0xff45666b, 0xff006574, 0xffd4eff3, 0xffc7e4e9),
            new Palette("تاریک", 0xff101916, 0xff182522, 0xffe7f2ef, 0xffb0c5bf, 0xff83dbc5,
                    0xff24443c, 0xff34534a, 0xff0c332a, 0xff263a34, 0xffffa9a4, true)
    };

    static Palette at(int index) {
        return index >= 0 && index < PALETTES.length ? PALETTES[index] : PALETTES[0];
    }

    private static Palette light(String name, int paper, int ink, int muted, int accent, int tint, int outline) {
        return new Palette(name, paper, Color.WHITE, ink, muted, accent, tint, outline,
                Color.WHITE, outline, 0xffa6272f, false);
    }

    private Appearance() {}
}
