package qupath.ext.cianalysis;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.util.List;

final class ImageDecorations {
    record Legend(String label, Color color) {}

    static void draw(BufferedImage image, double micronsPerPixel, List<Legend> legend) {
        if (image.getWidth() < 48 || image.getHeight() < 32)
            return;
        var graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int font = Math.clamp(Math.min(image.getWidth(), image.getHeight()) / 35, 9, 26);
            int margin = Math.max(4, font / 2);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, font));
            boolean calibrated = Double.isFinite(micronsPerPixel) && micronsPerPixel > 0;
            int maxWidth = calibrated && !legend.isEmpty()
                    ? image.getWidth() / 2 - 2 * margin : image.getWidth() - 2 * margin;
            if (calibrated)
                scale(graphics, image.getWidth(), image.getHeight(), micronsPerPixel, margin, maxWidth);
            if (!legend.isEmpty())
                legend(graphics, image.getWidth(), image.getHeight(), legend, margin, maxWidth);
        } finally {
            graphics.dispose();
        }
    }

    private static void scale(Graphics2D graphics, int width, int height, double pixelSize, int margin, int maxWidth) {
        int target = Math.min((int) (width * .24), maxWidth - 2 * margin);
        if (target < 5)
            return;
        double maximum = target * pixelSize;
        double exponent = Math.pow(10, Math.floor(Math.log10(maximum)));
        double ratio = maximum / exponent;
        double distance = (ratio >= 5 ? 5 : ratio >= 2 ? 2 : 1) * exponent;
        int length = Math.max(1, (int) Math.round(distance / pixelSize));
        String unit = distance >= 1_000 ? " mm" : " µm";
        double display = distance >= 1_000 ? distance / 1_000 : distance;
        String text = BigDecimal.valueOf(display).stripTrailingZeros().toPlainString() + unit;
        var font = graphics.getFontMetrics();
        int panelWidth = Math.max(length, font.stringWidth(text)) + 2 * margin;
        if (panelWidth > maxWidth)
            return;
        int panelHeight = font.getHeight() + 2 * margin + 3;
        int x = margin;
        int y = height - margin - panelHeight;
        drawPanel(graphics, x, y, panelWidth, panelHeight);
        graphics.setColor(Color.WHITE);
        graphics.drawString(text, x + (panelWidth - font.stringWidth(text)) / 2, y + margin + font.getAscent());
        graphics.fillRect(x + (panelWidth - length) / 2, y + margin + font.getHeight(),
                length, Math.max(2, graphics.getFont().getSize() / 9));
    }

    private static void legend(Graphics2D graphics, int width, int height,
                               List<Legend> entries, int margin, int maxWidth) {
        var font = graphics.getFontMetrics();
        int swatch = graphics.getFont().getSize();
        int available = maxWidth - swatch - 3 * margin;
        if (available < font.stringWidth("…"))
            return;
        int maxRows = Math.max(1, Math.min(12, (height / 2 - 2 * margin) / font.getHeight()));
        var shown = new java.util.ArrayList<>(entries.subList(0, Math.min(entries.size(), maxRows)));
        if (shown.size() > 1 && entries.size() > maxRows)
            shown.set(shown.size() - 1, new Legend("+" + (entries.size() - maxRows + 1) + " more", null));
        var labels = shown.stream().map(entry -> fitted(font, entry.label(), available)).toList();
        int panelWidth = labels.stream().mapToInt(font::stringWidth).max().orElse(0) + swatch + 3 * margin;
        int panelHeight = labels.size() * font.getHeight() + 2 * margin;
        int x = width - margin - panelWidth;
        int y = height - margin - panelHeight;
        drawPanel(graphics, x, y, panelWidth, panelHeight);
        for (int i = 0; i < labels.size(); i++) {
            int top = y + margin + i * font.getHeight();
            if (shown.get(i).color() != null) {
                graphics.setColor(shown.get(i).color());
                graphics.fillRoundRect(x + margin, top + (font.getHeight() - swatch) / 2, swatch, swatch, 2, 2);
            }
            graphics.setColor(Color.WHITE);
            graphics.drawString(labels.get(i), x + swatch + 2 * margin, top + font.getAscent());
        }
    }

    private static String fitted(java.awt.FontMetrics font, String title, int width) {
        if (font.stringWidth(title) <= width)
            return title;
        int end = title.length();
        while (end > 0 && font.stringWidth(title.substring(0, end) + "…") > width)
            end = title.offsetByCodePoints(end, -1);
        return title.substring(0, end) + "…";
    }

    private static void drawPanel(Graphics2D graphics, int x, int y, int width, int height) {
        graphics.setColor(new Color(0, 0, 0, 192));
        graphics.fillRoundRect(x, y, width, height, 6, 6);
    }
}
