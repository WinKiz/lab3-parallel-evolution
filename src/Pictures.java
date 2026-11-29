import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;

// A triangle is a convex polygon with three vertices. All records are immutable.
record Point(int x, int y) {}
record Triangle(Point a, Point b, Point c, int red, int green, int blue, int alpha) {}
record Individual(List<Triangle> polygons) {
    Individual {
        polygons = List.copyOf(polygons);
    }
}

final class Pictures {
    private final int width;
    private final int height;
    private final int[] targetPixels;
    private final ThreadLocal<BufferedImage> buffers;

    Pictures(BufferedImage target) {
        width = target.getWidth();
        height = target.getHeight();
        targetPixels = target.getRGB(0, 0, width, height, null, 0, width);
        buffers = ThreadLocal.withInitial(this::newImage);
    }

    int width() { return width; }
    int height() { return height; }

    private BufferedImage newImage() {
        return new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    }

    static BufferedImage load(Path path, int size) throws IOException {
        BufferedImage original = ImageIO.read(path.toFile());
        if (original == null) throw new IOException("Cannot read image: " + path);
        if (size == 0) return original;
        double scale = (double) size / Math.max(original.getWidth(), original.getHeight());
        int w = Math.max(1, (int) Math.round(original.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(original.getHeight() * scale));
        BufferedImage resized = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = resized.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(original, 0, 0, w, h, null);
        graphics.dispose();
        return resized;
    }

    BufferedImage render(Individual individual) {
        BufferedImage result = newImage();
        draw(individual, result);
        return result;
    }

    private void draw(Individual individual, BufferedImage result) {
        Graphics2D graphics = result.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        int[] x = new int[3];
        int[] y = new int[3];
        for (Triangle polygon : individual.polygons()) {
            x[0] = polygon.a().x(); x[1] = polygon.b().x(); x[2] = polygon.c().x();
            y[0] = polygon.a().y(); y[1] = polygon.b().y(); y[2] = polygon.c().y();
            graphics.setColor(new Color(polygon.red(), polygon.green(), polygon.blue(), polygon.alpha()));
            graphics.fillPolygon(x, y, 3);
        }
        graphics.dispose();
    }

    double fitness(Individual individual) {
        BufferedImage buffer = buffers.get();
        draw(individual, buffer);
        return similarity(pixels(buffer), targetPixels);
    }

    double similarity(BufferedImage first, BufferedImage second) {
        return similarity(pixels(first), pixels(second));
    }

    private static int[] pixels(BufferedImage image) {
        return ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    }

    private static double similarity(int[] first, int[] second) {
        long error = 0;
        for (int i = 0; i < first.length; i++) {
            int a = first[i];
            int b = second[i];
            error += Math.abs(((a >> 16) & 255) - ((b >> 16) & 255))
                    + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255))
                    + Math.abs((a & 255) - (b & 255));
        }
        return 1 - error / (765.0 * first.length);
    }

    static void save(BufferedImage image, Path path) throws IOException {
        if (!ImageIO.write(image, "png", path.toFile())) throw new IOException("PNG writer unavailable");
    }
}
