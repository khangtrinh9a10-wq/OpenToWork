package com.donateguard.url;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** Read only VietQR's monochrome grid. Never render a remote SVG or follow embedded links. */
final class VietQrGrid {
    private static final Pattern GRID = Pattern.compile(
            "<rect width=\"(\\d{2,3})\" height=\"\\1\" fill=\"#ffffff\"/>\\s*"
                    + "<path fill=\"#111111\" d=\"([M0-9 hvz-]{1,180000})\"(?: shape-rendering=\"crispEdges\")?/>");
    private static final Pattern RUN = Pattern.compile("M(\\d{1,3}) (\\d{1,3})h(\\d{1,3})v1h-\\3z");

    private VietQrGrid() {}

    static byte[] asPng(byte[] body) {
        if (body.length > 256_000) return null;
        var grid = GRID.matcher(new String(body, StandardCharsets.UTF_8));
        if (!grid.find()) return null;
        int n = Integer.parseInt(grid.group(1));
        String commands = grid.group(2);
        if (n < 21 || n > 177 || (n - 21) % 4 != 0 || grid.find()) return null;

        int scale = 6;
        int side = (n + 8) * scale;
        var img = new BufferedImage(side, side, BufferedImage.TYPE_BYTE_BINARY);
        var g = img.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, side, side);
            g.setColor(Color.BLACK);
            var run = RUN.matcher(commands);
            for (int pos = 0; pos < commands.length(); pos = run.end()) {
                if (!run.region(pos, commands.length()).lookingAt()) return null;
                int x = Integer.parseInt(run.group(1));
                int y = Integer.parseInt(run.group(2));
                int length = Integer.parseInt(run.group(3));
                if (length == 0 || x + length > n || y >= n) return null;
                g.fillRect((x + 4) * scale, (y + 4) * scale, length * scale, scale);
            }
        } finally {
            g.dispose();
        }
        try {
            var out = new ByteArrayOutputStream();
            return ImageIO.write(img, "png", out) ? out.toByteArray() : null;
        } catch (IOException ex) {
            return null;
        }
    }
}
