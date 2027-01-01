package io.github.ouse.deskkeys;

final class UpdatePolicy {
    static long delay(int failures) {
        if (failures <= 0) return 86400000L;
        return Math.min(21600000L, 300000L << Math.min(7, failures - 1));
    }

    static long remaining(long now, long last, int failures) {
        if (last <= 0 || now < last) return 0;
        return Math.max(0, delay(failures) - (now - last));
    }

    static boolean resume(int status, String range, long offset, long size) {
        return offset > 0 && offset < size && status == 206
                && ("bytes " + offset + "-" + (size - 1) + "/" + size).equals(range);
    }
}
