package potager.tiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javafx.scene.image.Image;
import potager.geo.WebMercator;

/**
 * Fournit les images 256x256 des tuiles vectorielles locales.
 * Lecture, décodage et rendu se font sur le fil d'exécution de l'interface
 * (aucun multithreading), les résultats étant conservés dans un cache LRU.
 */
public final class TileProvider {

  /**
   * Point d'intérêt nommé extrait d'une tuile (restaurant, commerce, école...).
   */
  public record PointOfInterest(double latitude, double longitude, String name, String category) {
  }

  private static final int MAX_CACHED_TILES = 512;

  private final Path tilesDirectory;
  private int minZoom = 10;
  private int maxZoom = 16;
  private final Map<String, List<PointOfInterest>> poisByTile = new LinkedHashMap<>();
  private final Map<String, Image> cache = new LinkedHashMap<>(64, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
      if (size() > MAX_CACHED_TILES) {
        poisByTile.remove(eldest.getKey());
        return true;
      }
      return false;
    }
  };

  public TileProvider(Path tilesDirectory) {
    this.tilesDirectory = tilesDirectory;
    detecterZooms();
  }

  /**
   * @return l'image de la tuile, ou {@code null} si elle n'existe pas localement.
   */
  public Image tile(int zoom, int x, int y) {
    String key = zoom + "/" + x + "/" + y;
    if (cache.containsKey(key)) {
      return cache.get(key);
    }
    Image image = null;
    Path file = tilesDirectory.resolve(String.valueOf(zoom))
        .resolve(String.valueOf(x))
        .resolve(y + ".pbf");
    if (Files.isRegularFile(file)) {
      try {
        List<VectorTileDecoder.Layer> layers = VectorTileDecoder.decode(Files.readAllBytes(file));
        image = TileRenderer.render(layers, zoom);
        poisByTile.put(key, extractPois(layers, zoom, x, y));
      } catch (IOException | RuntimeException e) {
        System.err.println("Tuile illisible " + key + " : " + e.getMessage());
      }
    }
    cache.put(key, image);
    return image;
  }

  /**
   * @return les POI nommés de la tuile, à condition qu'elle ait déjà été
   *         affichée.
   */
  public List<PointOfInterest> pointsOfInterest(int zoom, int x, int y) {
    return poisByTile.getOrDefault(zoom + "/" + x + "/" + y, List.of());
  }

  private static List<PointOfInterest> extractPois(List<VectorTileDecoder.Layer> layers,
      int zoom, int tileX, int tileY) {
    List<PointOfInterest> pois = new ArrayList<>();
    for (VectorTileDecoder.Layer layer : layers) {
      if (!layer.name().equals("poi")) {
        continue;
      }
      for (VectorTileDecoder.Feature feature : layer.features()) {
        String name = feature.attributes().get("name");
        if (name == null || feature.paths().isEmpty()) {
          continue;
        }
        double[] point = feature.paths().get(0);
        double longitude = WebMercator.tileXToLon(tileX + point[0] / layer.extent(), zoom);
        double latitude = WebMercator.tileYToLat(tileY + point[1] / layer.extent(), zoom);
        pois.add(new PointOfInterest(latitude, longitude, name,
            feature.attributes().getOrDefault("subclass", feature.attributes().getOrDefault("class", ""))));
      }
    }
    return pois;
  }

  public int minZoom() {
    return minZoom;
  }

  public int maxZoom() {
    return maxZoom;
  }

  /**
   * Niveaux de zoom presents sur le disque, l'outil de generation pouvant en
   * ajouter.
   */
  private void detecterZooms() {
    int min = Integer.MAX_VALUE;
    int max = Integer.MIN_VALUE;
    try (var contenu = Files.list(tilesDirectory)) {
      for (Path repertoire : contenu.toList()) {
        String nom = repertoire.getFileName().toString();
        if (Files.isDirectory(repertoire) && nom.matches("\\d+")) {
          int zoom = Integer.parseInt(nom);
          min = Math.min(min, zoom);
          max = Math.max(max, zoom);
        }
      }
    } catch (IOException e) {
      System.err.println("Répertoire de tuiles illisible : " + e.getMessage());
    }
    if (min <= max) {
      minZoom = min;
      maxZoom = max;
    }
  }
}
