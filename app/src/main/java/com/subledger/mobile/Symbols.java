package com.subledger.mobile;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Built-in line symbols a subscription icon can show instead of text: generic shapes (a note, a
 * cloud, a gamepad…), never brand logos. Each is an outline on a 24-unit grid, drawn through a
 * {@link Pen} so the same shapes render on Android ({@link Glyph#path}) and in a plain-Java
 * preview. Stroked with round caps and joins, 2 units wide. The keys are stored in backups: never
 * rename or remove one (unknown keys decode as no symbol).
 */
final class Symbols {
    /** Receives an outline. Angles are degrees clockwise from 3 o'clock, with y pointing down. */
    interface Pen {
        void moveTo(float x, float y);

        void lineTo(float x, float y);

        void cubicTo(float x1, float y1, float x2, float y2, float x, float y);

        /** Arc of the circle around (cx, cy); starts a new contour unless {@code connect}. */
        void arc(float cx, float cy, float r, float start, float sweep, boolean connect);

        void circle(float cx, float cy, float r);

        void roundRect(float left, float top, float right, float bottom, float radius);

        void close();

        /** Open polyline through (x, y) pairs. */
        default void line(float... points) {
            moveTo(points[0], points[1]);
            for (int i = 2; i < points.length; i += 2) {
                lineTo(points[i], points[i + 1]);
            }
        }

        /** Closed polygon through (x, y) pairs. */
        default void polygon(float... points) {
            line(points);
            close();
        }

        /** A round dot as wide as the stroke: a near-zero segment with round caps. */
        default void dot(float x, float y) {
            moveTo(x, y);
            lineTo(x + 0.01f, y);
        }
    }

    static final class Symbol {
        final String key;
        /** Chinese name, read out by screen readers. */
        final String label;
        private final Consumer<Pen> outline;

        Symbol(String key, String label, Consumer<Pen> outline) {
            this.key = key;
            this.label = label;
            this.outline = outline;
        }

        void draw(Pen pen) {
            outline.accept(pen);
        }
    }

    /** In picker order: media, digital, daily life, home and money, other. */
    static final List<Symbol> ALL = Collections.unmodifiableList(Arrays.asList(
            new Symbol("music", "音乐", p -> {
                p.line(9, 17, 9, 5.5f, 19, 3.5f, 19, 15);
                p.circle(6.5f, 17, 2.5f);
                p.circle(16.5f, 15, 2.5f);
            }),
            new Symbol("video", "影视", p -> {
                p.roundRect(3, 5, 21, 19, 3.5f);
                p.polygon(10, 9, 15, 12, 10, 15);
            }),
            new Symbol("tv", "电视", p -> {
                p.roundRect(3, 4.5f, 21, 16.5f, 2.5f);
                p.line(8.5f, 20, 15.5f, 20);
            }),
            new Symbol("headphones", "耳机", p -> {
                p.moveTo(4, 15);
                p.lineTo(4, 12);
                p.arc(12, 12, 8, 180, 180, true);
                p.lineTo(20, 15);
                p.roundRect(4, 13.5f, 8, 20, 2);
                p.roundRect(16, 13.5f, 20, 20, 2);
            }),
            new Symbol("camera", "相机", p -> {
                p.moveTo(8.5f, 7);
                p.lineTo(9.8f, 4.5f);
                p.lineTo(14.2f, 4.5f);
                p.lineTo(15.5f, 7);
                p.roundRect(3, 7, 21, 19.5f, 2.5f);
                p.circle(12, 13, 3.5f);
            }),
            new Symbol("game", "游戏", p -> {
                p.roundRect(2.5f, 6.5f, 21.5f, 17.5f, 5.5f);
                p.line(7.5f, 10, 7.5f, 14);
                p.line(5.5f, 12, 9.5f, 12);
                p.dot(15.5f, 10.8f);
                p.dot(17.5f, 13.2f);
            }),
            new Symbol("ai", "AI", p -> {
                p.moveTo(10, 5);
                p.cubicTo(10.6f, 9.4f, 11.6f, 10.4f, 16, 11);
                p.cubicTo(11.6f, 11.6f, 10.6f, 12.6f, 10, 17);
                p.cubicTo(9.4f, 12.6f, 8.4f, 11.6f, 4, 11);
                p.cubicTo(8.4f, 10.4f, 9.4f, 9.4f, 10, 5);
                p.close();
                p.line(18, 3.5f, 18, 7.5f);
                p.line(16, 5.5f, 20, 5.5f);
                p.line(17, 16.5f, 17, 20.5f);
                p.line(15, 18.5f, 19, 18.5f);
            }),
            new Symbol("cloud", "云盘", p -> {
                p.moveTo(7.5f, 19);
                p.cubicTo(4.9f, 19, 3, 17.1f, 3, 14.8f);
                p.cubicTo(3, 12.6f, 4.7f, 10.8f, 6.9f, 10.6f);
                p.cubicTo(7.6f, 7.4f, 10, 5.5f, 12.8f, 5.5f);
                p.cubicTo(16.2f, 5.5f, 18.9f, 8.1f, 19.1f, 11.5f);
                p.cubicTo(20.3f, 12.2f, 21, 13.5f, 21, 15);
                p.cubicTo(21, 17.2f, 19.3f, 19, 17, 19);
                p.close();
            }),
            new Symbol("code", "编程", p -> {
                p.line(8, 7, 3.5f, 12, 8, 17);
                p.line(16, 7, 20.5f, 12, 16, 17);
                p.line(13.5f, 5, 10.5f, 19);
            }),
            new Symbol("apps", "应用", p -> {
                p.roundRect(4, 4, 10.5f, 10.5f, 2);
                p.roundRect(13.5f, 4, 20, 10.5f, 2);
                p.roundRect(4, 13.5f, 10.5f, 20, 2);
                p.roundRect(13.5f, 13.5f, 20, 20, 2);
            }),
            new Symbol("globe", "网络", p -> {
                p.circle(12, 12, 9);
                p.line(3, 12, 21, 12);
                p.moveTo(12, 3);
                p.cubicTo(9.6f, 5.6f, 8.4f, 8.6f, 8.4f, 12);
                p.cubicTo(8.4f, 15.4f, 9.6f, 18.4f, 12, 21);
                p.cubicTo(14.4f, 18.4f, 15.6f, 15.4f, 15.6f, 12);
                p.cubicTo(15.6f, 8.6f, 14.4f, 5.6f, 12, 3);
                p.close();
            }),
            new Symbol("phone", "手机", p -> {
                p.roundRect(6, 2.5f, 18, 21.5f, 3);
                p.line(10.5f, 18, 13.5f, 18);
            }),
            new Symbol("book", "阅读", p -> {
                p.moveTo(12, 7);
                p.cubicTo(10, 5.5f, 7, 5, 3, 5);
                p.lineTo(3, 18);
                p.cubicTo(7, 18, 10, 18.5f, 12, 20);
                p.cubicTo(14, 18.5f, 17, 18, 21, 18);
                p.lineTo(21, 5);
                p.cubicTo(17, 5, 14, 5.5f, 12, 7);
                p.close();
                p.line(12, 7, 12, 20);
            }),
            new Symbol("learn", "学习", p -> {
                p.polygon(12, 4.5f, 22, 9, 12, 13.5f, 2, 9);
                p.moveTo(6, 11);
                p.lineTo(6, 15.5f);
                p.cubicTo(7.5f, 17, 9.6f, 18, 12, 18);
                p.cubicTo(14.4f, 18, 16.5f, 17, 18, 15.5f);
                p.lineTo(18, 11);
                p.line(22, 9, 22, 14);
            }),
            new Symbol("fitness", "健身", p -> {
                p.roundRect(5, 7, 8.5f, 17, 1.5f);
                p.roundRect(15.5f, 7, 19, 17, 1.5f);
                p.line(8.5f, 12, 15.5f, 12);
                p.line(2.5f, 10, 2.5f, 14);
                p.line(21.5f, 10, 21.5f, 14);
            }),
            new Symbol("health", "健康", p -> {
                p.moveTo(12, 20);
                p.cubicTo(7, 16.6f, 3, 13.2f, 3, 9);
                p.cubicTo(3, 6.2f, 5.1f, 4, 7.7f, 4);
                p.cubicTo(9.6f, 4, 11.1f, 5, 12, 6.6f);
                p.cubicTo(12.9f, 5, 14.4f, 4, 16.3f, 4);
                p.cubicTo(18.9f, 4, 21, 6.2f, 21, 9);
                p.cubicTo(21, 13.2f, 17, 16.6f, 12, 20);
                p.close();
            }),
            new Symbol("food", "餐饮", p -> {
                p.moveTo(5, 3.5f);
                p.lineTo(5, 8.5f);
                p.cubicTo(5, 10.2f, 6.1f, 11.3f, 7.75f, 11.3f);
                p.cubicTo(9.4f, 11.3f, 10.5f, 10.2f, 10.5f, 8.5f);
                p.lineTo(10.5f, 3.5f);
                p.line(7.75f, 3.5f, 7.75f, 20.5f);
                p.moveTo(18.5f, 20.5f);
                p.lineTo(18.5f, 3.5f);
                p.cubicTo(16.2f, 4.5f, 14.5f, 7.2f, 14.5f, 10.5f);
                p.cubicTo(14.5f, 12.5f, 15.9f, 13.5f, 18.5f, 13.5f);
            }),
            new Symbol("car", "出行", p -> {
                p.roundRect(3, 10, 21, 17, 2.5f);
                p.line(5.5f, 10, 7.2f, 5.5f, 16.8f, 5.5f, 18.5f, 10);
                p.line(6.5f, 17, 6.5f, 19.5f);
                p.line(17.5f, 17, 17.5f, 19.5f);
                p.dot(7, 13.5f);
                p.dot(17, 13.5f);
            }),
            new Symbol("home", "家庭", p -> {
                p.line(3, 11, 12, 3.8f, 21, 11);
                p.line(5.5f, 9.2f, 5.5f, 20, 18.5f, 20, 18.5f, 9.2f);
                p.line(10, 20, 10, 14.5f, 14, 14.5f, 14, 20);
            }),
            new Symbol("power", "水电", p -> p.polygon(13, 2.5f, 5, 13.5f, 11.5f, 13.5f, 10.5f, 21.5f,
                    19, 10.5f, 12.5f, 10.5f)),
            new Symbol("card", "会员卡", p -> {
                p.roundRect(2.5f, 5.5f, 21.5f, 18.5f, 2.5f);
                p.line(2.5f, 10, 21.5f, 10);
                p.line(6, 14.5f, 10, 14.5f);
            }),
            new Symbol("money", "理财", p -> {
                p.circle(12, 12, 9);
                p.line(8.8f, 7.5f, 12, 11.5f, 15.2f, 7.5f);
                p.line(12, 11.5f, 12, 17);
                p.line(9, 12, 15, 12);
                p.line(9, 14.6f, 15, 14.6f);
            }),
            new Symbol("shop", "购物", p -> {
                p.polygon(4.5f, 8, 19.5f, 8, 18.5f, 20.5f, 5.5f, 20.5f);
                p.moveTo(9, 11);
                p.lineTo(9, 7);
                p.arc(12, 7, 3, 180, 180, true);
                p.lineTo(15, 11);
            }),
            new Symbol("shield", "安全", p -> {
                p.moveTo(12, 3);
                p.lineTo(19.5f, 6);
                p.lineTo(19.5f, 11.5f);
                p.cubicTo(19.5f, 16, 16.3f, 19.5f, 12, 21);
                p.cubicTo(7.7f, 19.5f, 4.5f, 16, 4.5f, 11.5f);
                p.lineTo(4.5f, 6);
                p.close();
                p.line(8.8f, 12, 11, 14.2f, 15.2f, 10);
            }),
            new Symbol("mail", "邮箱", p -> {
                p.roundRect(3, 5, 21, 19, 2.5f);
                p.line(3.5f, 7, 12, 13, 20.5f, 7);
            }),
            new Symbol("chat", "社交", p -> {
                p.moveTo(6.5f, 4);
                p.lineTo(17.5f, 4);
                p.cubicTo(18.9f, 4, 20, 5.1f, 20, 6.5f);
                p.lineTo(20, 14);
                p.cubicTo(20, 15.4f, 18.9f, 16.5f, 17.5f, 16.5f);
                p.lineTo(11, 16.5f);
                p.lineTo(7, 20);
                p.lineTo(7, 16.5f);
                p.lineTo(6.5f, 16.5f);
                p.cubicTo(5.1f, 16.5f, 4, 15.4f, 4, 14);
                p.lineTo(4, 6.5f);
                p.cubicTo(4, 5.1f, 5.1f, 4, 6.5f, 4);
                p.close();
            }),
            new Symbol("key", "密码", p -> {
                p.circle(8, 16, 4);
                p.line(10.9f, 13.1f, 20, 4);
                p.line(16, 8, 18.5f, 10.5f);
                p.line(13.5f, 10.5f, 15.5f, 12.5f);
            }),
            new Symbol("gift", "礼物", p -> {
                p.roundRect(3.5f, 8, 20.5f, 12, 1.5f);
                p.line(5, 12, 5, 20, 19, 20, 19, 12);
                p.line(12, 8, 12, 20);
                p.moveTo(12, 8);
                p.cubicTo(11, 5, 9.8f, 4, 8.5f, 4);
                p.cubicTo(7.2f, 4, 6.5f, 4.9f, 6.5f, 5.9f);
                p.cubicTo(6.5f, 7.5f, 8.6f, 8, 12, 8);
                p.cubicTo(15.4f, 8, 17.5f, 7.5f, 17.5f, 5.9f);
                p.cubicTo(17.5f, 4.9f, 16.8f, 4, 15.5f, 4);
                p.cubicTo(14.2f, 4, 13, 5, 12, 8);
            }),
            new Symbol("doc", "文档", p -> {
                p.polygon(6, 3, 14, 3, 19, 8, 19, 21, 6, 21);
                p.line(14, 3, 14, 8, 19, 8);
                p.line(9, 12.5f, 16, 12.5f);
                p.line(9, 16.5f, 16, 16.5f);
            }),
            new Symbol("star", "收藏", p -> {
                float[] points = new float[20];
                for (int i = 0; i < 10; i++) {
                    double angle = Math.toRadians(-90 + 36 * i);
                    double radius = i % 2 == 0 ? 9.5 : 4.3;
                    points[2 * i] = (float) (12 + radius * Math.cos(angle));
                    points[2 * i + 1] = (float) (12.8 + radius * Math.sin(angle));
                }
                p.polygon(points);
            })));

    private Symbols() {
    }

    /** The symbol with this key, or null (also for null). */
    static Symbol find(String key) {
        if (key == null) {
            return null;
        }
        for (Symbol symbol : ALL) {
            if (symbol.key.equals(key)) {
                return symbol;
            }
        }
        return null;
    }
}
