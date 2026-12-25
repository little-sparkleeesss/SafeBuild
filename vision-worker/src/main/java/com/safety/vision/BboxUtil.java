package com.safety.vision;

/** Helpers for validating, rounding and clamping [x1,y1,x2,y2] pixel boxes. */
public final class BboxUtil {
    private BboxUtil() {
    }

    /** A raw detection box is usable when it has four finite coordinates with positive area. */
    public static boolean isValid(double[] bbox) {
        if (bbox == null || bbox.length != 4) {
            return false;
        }
        for (double v : bbox) {
            if (!Double.isFinite(v)) {
                return false;
            }
        }
        return bbox[2] > bbox[0] && bbox[3] > bbox[1];
    }

    /** Rounds and clamps a double box to [0,width] x [0,height]. */
    public static int[] clampToImage(double[] bbox, int width, int height) {
        if (bbox == null || bbox.length != 4) {
            return new int[] {0, 0, 0, 0};
        }
        int x1 = clamp((int) Math.round(bbox[0]), 0, width);
        int y1 = clamp((int) Math.round(bbox[1]), 0, height);
        int x2 = clamp((int) Math.round(bbox[2]), 0, width);
        int y2 = clamp((int) Math.round(bbox[3]), 0, height);
        return new int[] {x1, y1, x2, y2};
    }

    /** Clamps an already-rounded integer box to [0,width] x [0,height]. */
    public static int[] clampInts(int[] bbox, int width, int height) {
        if (bbox == null || bbox.length != 4) {
            return new int[] {0, 0, 0, 0};
        }
        return new int[] {
                clamp(bbox[0], 0, width),
                clamp(bbox[1], 0, height),
                clamp(bbox[2], 0, width),
                clamp(bbox[3], 0, height)
        };
    }

    public static boolean isNonEmpty(int[] bbox) {
        return bbox != null && bbox.length == 4 && bbox[2] > bbox[0] && bbox[3] > bbox[1];
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
