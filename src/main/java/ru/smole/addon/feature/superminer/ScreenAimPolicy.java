package ru.smole.addon.feature.superminer;

public final class ScreenAimPolicy {

    private ScreenAimPolicy() {}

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

        double fx = -sy * cp, fy = -sp, fz = cy * cp;
        double rx = cy, rz = sy;
        double ux = fy * rz - fz * 0.0;
        double uy = fz * rx - fx * rz;
        double uz = fx * 0.0 - fy * rx;

        double f = (dx * fx + dy * fy + dz * fz) / len;
        if (f <= 1e-9) return false;
        double r = (dx * rx + dz * rz) / len;
        double u = (dx * ux + dy * uy + dz * uz) / len;

        double halfV = Math.toRadians(fovDeg / 2.0) * margin;
        double halfH = Math.atan(Math.tan(Math.toRadians(fovDeg / 2.0)) * aspect) * margin;
        return Math.abs(Math.atan2(r, f)) <= halfH && Math.abs(Math.atan2(u, f)) <= halfV;
    }
}
