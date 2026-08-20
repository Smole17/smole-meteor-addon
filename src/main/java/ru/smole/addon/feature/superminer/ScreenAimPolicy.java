package ru.smole.addon.feature.superminer;

/**
 * Whether a block was on the player's SCREEN when it broke.
 *
 * <h2>Why a circle was the wrong shape</h2>
 *
 * <p>{@link BreakAimConePolicy} asks how many degrees off the view vector a block is and
 * compares that to one number. A screen is not a circle. Minecraft's {@code fov} option is the
 * VERTICAL field of view — 70 by default — so at 16:9 the screen spans about 35 degrees of
 * vertical half-width and about 51 of horizontal. Any single radius is therefore wrong in one
 * axis or the other: 60 degrees passes blocks well off the top of the screen, and 35 refuses
 * blocks plainly visible to the side. Both of those were measured — 60 let 16% of named breaks
 * land more than 45 degrees off-axis, and 35 cost 29% of the breaks per mining tick.
 *
 * <h2>What it is for</h2>
 *
 * <p>The standing requirement from the seat: "не должно быть вскопов блоков где голова не
 * была". That is a statement about the screen, not about an angle, and this is the gate that
 * states it directly. The named break aperture takes the block the PASS chose wherever it is in
 * range, and the head is deliberately NOT snapped onto it (rotating for the packet
 * desynchronises the movement Grim simulates, and snapping twenty times a second is what an aim
 * check looks for) — so the BREAK waits for the glide instead, and this decides how long.
 *
 * <p>The projection is exact rather than an approximation of one: the target offset is resolved
 * into the camera's own right/up/forward basis and each axis compared to its own half-width.
 * Anything at or behind the eye plane is off screen by definition.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class ScreenAimPolicy {

    private ScreenAimPolicy() {}

    /**
     * Whether the offset {@code (dx, dy, dz)} from the eye falls inside the rendered screen.
     *
     * @param viewYaw   head yaw in Minecraft's convention (degrees, 0 = +Z, growing clockwise)
     * @param viewPitch head pitch (degrees, positive = looking down)
     * @param fovDeg    the {@code fov} option — VERTICAL field of view, in degrees
     * @param aspect    viewport width / height
     * @param margin    fraction of the screen to allow; 1.0 is exactly the edge, 0 or less
     *                  switches the gate off entirely
     */
    public static boolean onScreen(double viewYaw, double viewPitch,
                                   double dx, double dy, double dz,
                                   double fovDeg, double aspect, double margin) {
        if (margin <= 0) return true;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len <= 1e-9) return true;

        double yaw = Math.toRadians(viewYaw);
        double pitch = Math.toRadians(viewPitch);
        double sy = Math.sin(yaw), cy = Math.cos(yaw);
        double sp = Math.sin(pitch), cp = Math.cos(pitch);

        // Minecraft's camera basis. Forward is the look vector; right is horizontal and
        // perpendicular to it; up is forward x right, so the three are right-handed.
        double fx = -sy * cp, fy = -sp, fz = cy * cp;
        double rx = cy, rz = sy;
        double ux = fy * rz - fz * 0.0;
        double uy = fz * rx - fx * rz;
        double uz = fx * 0.0 - fy * rx;

        double f = (dx * fx + dy * fy + dz * fz) / len;
        if (f <= 1e-9) return false;                    // at or behind the eye plane
        double r = (dx * rx + dz * rz) / len;
        double u = (dx * ux + dy * uy + dz * uz) / len;

        double halfV = Math.toRadians(fovDeg / 2.0) * margin;
        double halfH = Math.atan(Math.tan(Math.toRadians(fovDeg / 2.0)) * aspect) * margin;
        return Math.abs(Math.atan2(r, f)) <= halfH && Math.abs(Math.atan2(u, f)) <= halfV;
    }
}
