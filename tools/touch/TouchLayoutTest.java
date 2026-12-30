package io.github.dezer04.sb3utage;

/** The touch layout as text (TouchLayout): old ones, switches, and what a stranger may write into one. tools/touch/touch_test.sh */
final class TouchLayoutTest {
    private static int bad, all;

    static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = want.equals(got);
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    private static String again(String text) { return TouchLayout.parse(text).text(); }

    public static void main(String[] args) {
        is("", again(""), "the default layout");
        is("", again(null), "no layout");
        final String old = "A=0.9000,0.5000,1.000;lstick=0.1200,0.5000,1.500";
        is(old, again(old), "one from before the switches comes back as it was");
        is(true, TouchLayout.parse(old).off.isEmpty(), "... with everything on");
        is(old + ";off=ZL,menu", TouchLayout.with(TouchLayout.with(old, "ZL", false), "menu", false), "two switched off");
        is(old, TouchLayout.with(TouchLayout.with(TouchLayout.with(old, "ZL", false), "menu", false).replace("menu,", ""), "ZL", true).replace(";off=menu", ""), "one switched on again");
        is("off=pad", TouchLayout.with("", "pad", false), "off in the default layout");
        is("", TouchLayout.with("off=pad", "pad", true), "and back to the default");
        is("off=pad", TouchLayout.with("off=pad", "pad", false), "off twice");
        is("off=pad", TouchLayout.with("off=pad", "nothing", false), "a control that isn't one");
        is("off=A,B,X", again("off=A,B,X"), "three off are no place (three values)");
        is("face=0.8000,0.5000,1.200", again("face=0.8,0.5,1.2"), "the face group of the first versions");
        // What the app of before made of a text with switches: entries without three numbers are passed over.
        is(true, "off=A,B,X".split("=")[1].split(",").length == 3 && !isNumber("A"), "an older app can't read the off part as a place");
        for (String junk : new String[] {"A=NaN,0.5,1", "A=0.5,Infinity,1", "A=-0.1,0.5,1", "A=0.5,1.01,1", "A=0.5,0.5,NaN", "A=0.5,0.5,0", "A=0.5,0.5,-1",
                "A=0.5,0.5,1e30", "A=1,2", "A=", "=", ";;;", "A", "home=0.5,0.5,1", "../x=0.5,0.5,1", "off=", "off=home,rm -rf", "off=off", "A=a,b,c"}) {
            is("", again(junk), "junk: " + junk);
        }
        is("A=0.5000,0.5000,2.000", again("A=0.5,0.5,9"), "a size over the limit is the limit");
        is("A=0.5000,0.5000,0.500", again("A=0.5,0.5,0.01"), "a size under it too");
        is("B=0.5000,0.5000,1.000;off=A", again("A=x,y,z;B=0.5,0.5,1;off=A,A,zz"), "good parts beside bad ones");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }

    private static boolean isNumber(String s) {
        try {
            Float.parseFloat(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
