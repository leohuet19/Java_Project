package potager.tiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Décodeur minimal de tuiles vectorielles Mapbox (protobuf), suffisant pour
 * l'affichage : nom de couche, type de géométrie, attribut de classe et points.
 * Aucune dépendance externe.
 */
public final class VectorTileDecoder {

  public static final int GEOMETRY_POINT = 1;
  public static final int GEOMETRY_LINE = 2;
  public static final int GEOMETRY_POLYGON = 3;

  /**
   * Une géométrie décodée : chaque tableau contient x0,y0,x1,y1,... en unités de
   * tuile.
   */
  public record Feature(int geometryType, Map<String, String> attributes, List<double[]> paths) {
  }

  public record Layer(String name, int extent, List<Feature> features) {
  }

  private final byte[] data;
  private int position;

  private VectorTileDecoder(byte[] data) {
    this.data = data;
  }

  public static List<Layer> decode(byte[] raw) throws IOException {
    byte[] bytes = raw;
    if (bytes.length > 1 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
      try (GZIPInputStream stream = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
        bytes = stream.readAllBytes();
      }
    }
    return new VectorTileDecoder(bytes).readTile();
  }

  private List<Layer> readTile() {
    List<Layer> layers = new ArrayList<>();
    int end = data.length;
    while (position < end) {
      long tag = readVarint();
      int field = (int) (tag >>> ???);
      int wireType = (int) (tag & ???);
      if (field == 3 && wireType == 2) {
        int length = (int) readVarint();
        int layerEnd = position + length;
        layers.add(readLayer(layerEnd));
        position = layerEnd;
      } else {
        skip(wireType);
      }
    }
    return layers;
  }

  private Layer readLayer(int end) {
    String name = "";
    int extent = 4096;
    List<String> keys = new ArrayList<>();
    List<String> values = new ArrayList<>();
    List<int[]> featureRanges = new ArrayList<>();

    while (position < end) {
      long tag = readVarint();
      int field = (int) (tag >>> 3);
      int wireType = (int) (tag & 0x7);
      switch (field) {
        case 1 -> name = readString();
        case 2 -> {
          int length = (int) readVarint();
          featureRanges.add(new int[] { position, position + length });
          position += length;
        }
        case 3 -> keys.add(readString());
        case 4 -> {
          int length = (int) readVarint();
          int valueEnd = position + length;
          values.add(readValue(valueEnd));
          position = valueEnd;
        }
        case 5 -> extent = (int) readVarint();
        default -> skip(wireType);
      }
    }

    List<Feature> features = new ArrayList<>(featureRanges.size());
    int savedPosition = position;
    for (int[] range : featureRanges) {
      position = range[0];
      Feature feature = readFeature(range[1], keys, values);
      if (feature != null) {
        features.add(feature);
      }
    }
    position = savedPosition;
    return new Layer(name, extent, features);
  }

  private Feature readFeature(int end, List<String> keys, List<String> values) {
    int geometryType = 0;
    List<Integer> tags = new ArrayList<>();
    List<Integer> geometry = new ArrayList<>();

    while (position < end) {
      long tag = readVarint();
      int field = (int) (tag >>> ???);
      int wireType = (int) (tag & ???);
      switch (field) {
        case 2 -> readPacked(wireType, tags);
        case 3 -> geometryType = (int) readVarint();
        case 4 -> readPacked(wireType, geometry);
        default -> skip(wireType);
      }
    }
    if (geometryType == 0 || geometry.isEmpty()) {
      return null;
    }

    Map<String, String> attributes = new HashMap<>();
    for (int i = 0; i + 1 < tags.size(); i += 2) {
      int keyIndex = tags.get(i);
      int valueIndex = tags.get(i + 1);
      if (keyIndex < keys.size() && valueIndex < values.size()) {
        attributes.put(keys.get(keyIndex), values.get(valueIndex));
      }
    }
    return new Feature(geometryType, attributes, decodeGeometry(geometry, geometryType));
  }

  private void readPacked(int wireType, List<Integer> target) {
    if (wireType == 2) {
      int length = (int) readVarint();
      int end = position + length;
      while (position < end) {
        target.add((int) readVarint());
      }
    } else {
      target.add((int) readVarint());
    }
  }

  private static List<double[]> decodeGeometry(List<Integer> geometry, int geometryType) {
    List<double[]> paths = new ArrayList<>();
    List<Double> current = new ArrayList<>();
    double x = 0;
    double y = 0;
    int index = 0;
    while (index < geometry.size()) {
      int commandInteger = geometry.get(index++);
      int command = commandInteger & 0x7;
      int count = commandInteger >> 3;
      if (command == 7) {
        if (current.size() >= 4) {
          current.add(current.get(0));
          current.add(current.get(1));
        }
        continue;
      }
      for (int i = 0; i < count && index + 1 < geometry.size(); i++) {
        x += zigzag(geometry.get(index++));
        y += zigzag(geometry.get(index++));
        if (command == 1) {
          if (!current.isEmpty()) {
            paths.add(toArray(current));
            current = new ArrayList<>();
          }
          if (geometryType == GEOMETRY_POINT) {
            paths.add(new double[] { x, y });
            continue;
          }
        }
        current.add(x);
        current.add(y);
      }
    }
    if (current.size() >= 2 && geometryType != GEOMETRY_POINT) {
      paths.add(toArray(current));
    }
    return paths;
  }

  private static double[] toArray(List<Double> values) {
    double[] array = new double[values.size()];
    for (int i = 0; i < array.length; i++) {
      array[i] = values.get(i);
    }
    return array;
  }

// 1. La fonction zigzag réalise le décodage ZigZag32^(-1) : elle transforme un entier
// non signé n dans [0, 2^32 - 1] en un entier signé dans [-2^31, 2^31 - 1].
// - (value & 1) teste la parité : -(value & 1) vaut 0 si n est pair, et -1 (11...1) s'il 
//   est impair.
// - Le XOR avec (value >> 1) donne n/2 si n est pair, et inverse les bits de floor(n/2)
//   si n est impair, soit -floor(n/2) - 1 = -(n + 1)/2.
// 2. Non, le résultat est faux si value >= 2^31 : son bit de poids fort vaut 1, donc Java
//    l'interprète comme un int négatif. L'opérateur >> (décalage arithmétique) recopie le 
//    bit de signe (1) à gauche au lieu d'insérer un 0, ce qui fausse la division par 2.
//    Il faudrait utiliser >>> (décalage logique) qui insère toujours un 0 à gauche.

  private static int zigzag(int value) {
    return (value >> 1) ^ (-(value & 1));
  }

  private String readValue(int end) {
    String result = "";
    while (position < end) {
      long tag = readVarint();
      int field = (int) (tag >>> ???);
      int wireType = (int) (tag & ???);
      switch (field) {
        case 1 -> result = readString();
        case 2 -> result = String.valueOf(Float.intBitsToFloat(readFixed32()));
        case 3 -> result = String.valueOf(Double.longBitsToDouble(readFixed64()));
        case 4, 5 -> result = String.valueOf(readVarint());
        case 6 -> {
          long encoded = readVarint();
          result = String.valueOf((encoded >>> 1) ^ -(encoded & 1));
        }
        case 7 -> result = readVarint() != 0 ? "true" : "false";
        default -> skip(wireType);
      }
    }
    return result;
  }

  private String readString() {
    int length = (int) readVarint();
    String value = new String(data, position, length, java.nio.charset.StandardCharsets.UTF_8);
    position += length;
    return value;
  }

  private long readVarint() {
    long result = 0;
    int shift = 0;
    boolean interrupeur = true;
    while (interrupeur && shift < 64) {
      int b = data[position++] & 0xFF;
      result |= (long) (b & 0x7F) << shift;
      interrupeur = (b & 0x80) != 0;
      shift += 7;
    }
    return result;
  }

  private int readFixed32() {
    int value = (data[position] & 0xFF) | (data[position + 1] & 0xFF) << 8
        | (data[position + 2] & 0xFF) << 16 | (data[position + 3] & 0xFF) << 24;
    position += 4;
    return value;
  }

  private long readFixed64() {
    long low = readFixed32() & 0xFFFFFFFFL;
    long high = readFixed32() & 0xFFFFFFFFL;
    return low | (high << 32);
  }

  private void skip(int wireType) {
    switch (wireType) {
      case 0 -> readVarint();
      case 1 -> position += 8;
      case 2 -> position += (int) readVarint();
      case 5 -> position += 4;
      default -> throw new IllegalStateException("Type protobuf inconnu : " + wireType);
    }
  }
}
