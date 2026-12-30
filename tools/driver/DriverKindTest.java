package io.github.dezer04.sb3utage;

/** Which packages are asked about on which phones (DriverKind). Run by driver_test.sh. */
public final class DriverKindTest {
    private static int all, bad;

    private static void is(String want, String got, String what) {
        ++all;
        final boolean good = want.equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + ", wanted " + want));
    }

    public static void main(String[] args) {
        final String powerVr = "PowerVR Rogue GE8320", mali = "Mali-G57 MC2", adreno = "Adreno (TM) 650";
        final String freedreno = "libvulkan_freedreno.so", arm = "libGLES_mali.so";
        is("Adreno", DriverKind.other("Mesa Turnip driver v25.3.0", freedreno, powerVr), "Turnip on a PowerVR: the player's OPPO A16");
        is("Adreno", DriverKind.other("Turnip", freedreno, mali), "Turnip on a Mali");
        is("Adreno", DriverKind.other("v25 R4", freedreno, mali), "known by its library alone");
        is("Adreno", DriverKind.other("TURNIP R18", "driver.so", mali), "known by its name alone");
        is("Adreno", DriverKind.other("Qualcomm 744.19", "vulkan.ad0744.so", mali), "Qualcomm's own driver");
        is("null", DriverKind.other("Turnip", freedreno, adreno), "Turnip on an Adreno");
        is("null", DriverKind.other("Turnip", freedreno, "ANGLE (Qualcomm, Adreno (TM) 740, OpenGL ES 3.2)"), "an Adreno behind ANGLE");
        is("Mali", DriverKind.other("malisx2", arm, adreno), "malisx2 on an Adreno");
        is("Mali", DriverKind.other("malisx2", "vulkan.so", powerVr), "malisx2 on a PowerVR");
        is("null", DriverKind.other("malisx2", arm, mali), "malisx2 on a Mali");
        is("null", DriverKind.other("malisx2", arm, "Immortalis-G925 MC12"), "an Immortalis is a Mali");
        is("null null", DriverKind.other("Turnip", freedreno, "") + " " + DriverKind.other("Turnip", freedreno, null), "a GPU that could not be read: no question");
        is("null null", DriverKind.other("My driver", "vulkan.so", adreno) + " " + DriverKind.other("My driver", "vulkan.so", powerVr), "a package nothing is known of: no question");
        is("null", DriverKind.other("Normalized driver", "vulkan.so", adreno), "\"mali\" inside another word is not Mali");
        is("null", DriverKind.other("Turnip and malisx2", "vulkan.so", powerVr), "both named: no question");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
