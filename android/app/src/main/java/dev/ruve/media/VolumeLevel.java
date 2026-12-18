package dev.ruve.media;
final class VolumeLevel {
    static int clamp(int value){return Math.max(0,Math.min(100,value));}
    static int step(int value,boolean up){return clamp(clamp(value)+(up?5:-5));}
    static int confirmed(int value){return value>=0&&value<=100?value:-1;}
}
