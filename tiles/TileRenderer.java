package potager.tiles;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.shape.FillRule;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;

/** Dessine une tuile vectorielle décodée dans une image 256x256. */
public final class TileRenderer {

  private static final int SIZE = 256;
  private static final Color BACKGROUND = Color.web("#f6f2ea");
  private static final List<double[]> occupied = new ArrayList<>();

  private TileRenderer() {
  }

  public static Image render(List<VectorTileDecoder.Layer> layers, int zoom) {
    Canvas canvas = new Canvas(SIZE, SIZE);
    GraphicsContext context = canvas.getGraphicsContext2D();
    context.setFill(BACKGROUND);
    context.fillRect(0, 0, SIZE, SIZE);
    context.setLineCap(StrokeLineCap.ROUND);
    context.setLineJoin(StrokeLineJoin.ROUND);

    drawLayer(context, layers, "landcover");
    drawLayer(context, layers, "landuse");
    drawLayer(context, layers, "park");
    drawLayer(context, layers, "water");
    drawLayer(context, layers, "waterway");
    drawLayer(context, layers, "aeroway");
    drawLayer(context, layers, "building");
    drawLayer(context, layers, "transportation");

    if (zoom >= 15) {
      occupied.clear();
      drawStreetNames(context, layers);
      drawPois(context, layers, zoom);
    }

    WritableImage image = new WritableImage(SIZE, SIZE);
    canvas.snapshot(null, image);
    return image;
  }

  /** Nom des rues, dessin\u00e9 une fois par voie au milieu du trac\u00e9. */
  private static void drawStreetNames(GraphicsContext context, List<VectorTileDecoder.Layer> layers) {
    context.setFont(Font.font("Arial", FontWeight.BOLD, 10));
    Set<String> alreadyDrawn = new HashSet<>();
    for (VectorTileDecoder.Layer layer : layers) {
      if (!layer.name().equals("transportation_name")) {
        continue;
      }
      double scale = SIZE / (double) layer.extent();
      for (VectorTileDecoder.Feature feature : layer.features()) {
        String name = feature.attributes().get("name");
        if (name == null || feature.paths().isEmpty() || !alreadyDrawn.add(name)) {
          continue;
        }
        double[] path = feature.paths().get(0);
        int middle = (path.length / 4) * 2;
        label(context, name, path[middle] * scale, path[middle + 1] * scale, Color.web("#111827"), 10);
      }
    }
  }

  /** Commerces et services : pastille color\u00e9e et nom. */
  private static void drawPois(GraphicsContext context, List<VectorTileDecoder.Layer> layers, int zoom) {
    context.setFont(Font.font("Arial", FontWeight.BOLD, 11));
    for (VectorTileDecoder.Layer layer : layers) {
      if (!layer.name().equals("poi")) {
        continue;
      }
      double scale = SIZE / (double) layer.extent();
      for (VectorTileDecoder.Feature feature : layer.features()) {
        if (feature.paths().isEmpty()) {
          continue;
        }
        String category = feature.attributes().getOrDefault("subclass",
            feature.attributes().getOrDefault("class", ""));
        Color color = poiColor(category);
        if (color == null) {
          continue;
        }
        double x = feature.paths().get(0)[0] * scale;
        double y = feature.paths().get(0)[1] * scale;
        context.setFill(color);
        context.fillOval(x - 4, y - 4, 8, 8);
        String name = feature.attributes().get("name");
        if (name != null && zoom >= 16) {
          label(context, name, x + 8, y + 4, color.darker(), 11);
        }
      }
    }
  }

  private static Color poiColor(String category) {
    return switch (category) {
      case "restaurant", "fast_food", "pizza", "burger", "cafe", "bar", "pub", "ice_cream" -> Color.web("#c2410c");
      case "bakery", "supermarket", "grocery", "convenience", "butcher", "greengrocer" -> Color.web("#1d4ed8");
      case "pharmacy", "hospital", "doctors", "school", "college", "town_hall", "post" -> Color.web("#047857");
      default -> null;
    };
  }

  /** Texte avec halo blanc, ignore s'il empiete sur un libelle deja pose. */
  private static void label(GraphicsContext context, String text, double x, double y, Color color,
      double taillePolice) {
    double largeur = text.length() * taillePolice * 0.55;
    double hauteur = taillePolice;
    for (double[] pose : occupied) {
      if (x < pose[0] + pose[2] && x + largeur > pose[0]
          && y - hauteur < pose[1] && y > pose[1] - pose[3]) {
        return;
      }
    }
    occupied.add(new double[] { x, y, largeur, hauteur });

    context.setStroke(Color.web("#ffffff", 0.95));
    context.setLineWidth(3.0);
    context.strokeText(text, x, y);
    context.setFill(color);
    context.fillText(text, x, y);
  }

  private static void drawLayer(GraphicsContext context, List<VectorTileDecoder.Layer> layers, String name) {
    for (VectorTileDecoder.Layer layer : layers) {
      if (!layer.name().equals(name)) {
        continue;
      }
      double scale = SIZE / (double) layer.extent();
      for (VectorTileDecoder.Feature feature : layer.features()) {
        paint(context, name, feature, scale);
      }
    }
  }

  private static void paint(GraphicsContext context, String layerName,
      VectorTileDecoder.Feature feature, double scale) {
    String featureClass = feature.attributes().getOrDefault("class", "");
    if (feature.geometryType() == VectorTileDecoder.GEOMETRY_POLYGON) {
      Color fill = polygonColor(layerName, featureClass);
      if (fill == null) {
        return;
      }
      context.setFill(fill);
      fillPolygon(context, feature.paths(), scale);
      return;
    }
    if (feature.geometryType() == VectorTileDecoder.GEOMETRY_LINE) {
      double width = lineWidth(layerName, featureClass);
      if (width <= 0) {
        return;
      }
      context.setStroke(lineColor(layerName, featureClass));
      context.setLineWidth(width);
      for (double[] path : feature.paths()) {
        strokePath(context, path, scale);
      }
    }
  }

  private static Color polygonColor(String layerName, String featureClass) {
    return switch (layerName) {
      case "water" -> Color.web("#a5c9e8");
      case "building" -> Color.web("#dcd2c7");
      case "park" -> Color.web("#d6ecc0");
      case "aeroway" -> Color.web("#e6e1dc");
      case "landcover" -> switch (featureClass) {
        case "wood", "forest", "grass", "farmland" -> Color.web("#d3e6bd");
        case "sand" -> Color.web("#f2e6c8");
        default -> Color.web("#e4ebdd");
      };
      case "landuse" -> Color.web("#ece7e0");
      default -> null;
    };
  }

  private static Color lineColor(String layerName, String featureClass) {
    if (layerName.equals("waterway")) {
      return Color.web("#a5c9e8");
    }
    return switch (featureClass) {
      case "motorway" -> Color.web("#e9906a");
      case "trunk", "primary" -> Color.web("#f0b878");
      case "secondary", "tertiary" -> Color.web("#e8d68a");
      case "rail", "transit" -> Color.web("#b6b6b6");
      case "path", "track" -> Color.web("#c0a68a");
      default -> Color.web("#ffffff");
    };
  }

  private static double lineWidth(String layerName, String featureClass) {
    if (layerName.equals("waterway")) {
      return 1.5;
    }
    return switch (featureClass) {
      case "motorway" -> 4.0;
      case "trunk", "primary" -> 3.0;
      case "secondary", "tertiary" -> 2.2;
      case "minor", "service" -> 1.4;
      case "rail", "transit" -> 1.0;
      case "path", "track" -> 0.8;
      default -> 1.0;
    };
  }

  /**
   * Remplit tous les anneaux d'un polygone dans un seul chemin : avec la règle
   * pair-impair, les anneaux intérieurs (îles, cours) restent des trous.
   */
  private static void fillPolygon(GraphicsContext context, List<double[]> rings, double scale) {
    context.beginPath();
    boolean empty = true;
    for (double[] ring : rings) {
      if (ring.length < 6) {
        continue;
      }
      context.moveTo(ring[0] * scale, ring[1] * scale);
      for (int i = 2; i < ring.length; i += 2) {
        context.lineTo(ring[i] * scale, ring[i + 1] * scale);
      }
      context.closePath();
      empty = false;
    }
    if (empty) {
      return;
    }
    context.setFillRule(FillRule.EVEN_ODD);
    context.fill();
    context.setFillRule(FillRule.NON_ZERO);
  }

  private static void strokePath(GraphicsContext context, double[] path, double scale) {
    if (path.length < 4) {
      return;
    }
    context.beginPath();
    context.moveTo(path[0] * scale, path[1] * scale);
    for (int i = 2; i < path.length; i += 2) {
      context.lineTo(path[i] * scale, path[i + 1] * scale);
    }
    context.stroke();
  }
}
