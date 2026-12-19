package com.generated.hello;

public final class ServerConfig {
    private ServerConfig() {}

    private static String decode(int[] data, int salt) {
        if (data == null || data.length == 0) return "";
        char[] out = new char[data.length];
        for (int i = 0; i < data.length; i++) {
            out[i] = (char) (data[i] ^ ((salt + i * 31) & 0xff));
        }
        return new String(out);
    }

    // Exact Dex2C target: the app's remote WebView start URL.
    public static String getBaseUrl() {
        return decode(new int[] { 197, 184, 159, 122, 90, 114, 72, 169, 205, 161, 143, 110, 78, 110, 60, 17, 240, 147 }, 173);
    }

    // Exact Dex2C target: the update API server URL.
    public static String getUpdateServerUrl() {
        return decode(new int[] { 51, 14, 237, 200, 164, 204, 58, 27, 36, 8, 249, 130, 174, 158, 102, 2, 57, 29, 236, 202, 233, 149, 108, 80, 38, 78, 233, 212, 203, 174, 142, 38, 20, 117, 3, 241, 199, 251, 129, 123, 30, 51, 1, 251, 130, 247, 156, 103, 27, 100, 6, 230, 213, 163, 139, 96, 70, 48, 79, 227, 240, 211, 241, 148, 111, 78, 41, 11, 173, 153, 250, 142, 122, 66, 124, 4, 224, 131, 172, 156, 96, 4, 57, 9, 224, 195, 182, 202, 103, 71, 55, 76, 23, 234, 201, 172, 136, 32, 22, 119, 13, 255, 197, 249, 135, 125, 28, 49, 31, 229, 128, 175, 138, 96, 71, 102, 8, 232, 215, 161, 141, 102, 68, 50, 113, 29, 242, 209 }, 91);
    }
}
