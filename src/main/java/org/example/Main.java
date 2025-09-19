package org.example;

public class Main {
    public static void main(String[] args) {
        ConcurrentMap<String, String> map = new ConcurrentMap<>();
        var handler = map.getThreadLockManager();
        map.insert("abc", "def", handler);
        map.insert("asdf", "lsdkfjsldfj", handler);
        map.insert("sdf", "lsdkfdkdjl", handler);
        map.insert("fdf", "lsdkdkdjl", handler);
        map.insert("fdk", "dkdjl", handler);
        System.out.println(map.find("fdf", handler));
    }
}