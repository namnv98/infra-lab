package vn.namnv.demo.lib;

/** Logic dùng chung giữa các service (ví dụ: tạo lời chào chuẩn hoá). */
public final class Greeting {
    private Greeting() {}

    /** "Xin chào, Nam!" — tên rỗng / null → "bạn". */
    public static String of(String name) {
        String n = (name == null || name.isBlank()) ? "bạn" : capitalize(name.trim());
        return "Xin chào, " + n + "!";
    }

    static String capitalize(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
