package live.tomato;

import java.util.*;
import java.util.regex.Pattern;

// Tiny local multinomial Naive Bayes model. It chooses an explanation, never an order fact.
enum Intent {
  STATUS(
      "where is my order",
      "track my rider",
      "when will it arrive",
      "what is the eta",
      "show delivery status",
      "where is the driver"),
  DELAY(
      "why is my order delayed",
      "why is it late",
      "what caused the delay",
      "it is taking too long",
      "why am i still waiting",
      "what is holding up delivery");

  private final Map<String, Integer> counts = new HashMap<>();
  private int size;
  private static final Set<String> vocabulary = new HashSet<>();

  static {
    for (var model : values()) vocabulary.addAll(model.counts.keySet());
  }

  Intent(String... samples) {
    for (String sample : samples)
      for (String token : sample.split(" ")) {
        counts.merge(token, 1, Integer::sum);
        size++;
      }
  }

  private double score(String input) {
    return Pattern.compile("[^a-z]+")
        .splitAsStream(input.toLowerCase(Locale.ROOT))
        .filter(vocabulary::contains)
        .mapToDouble(
            word -> Math.log((1.0 + counts.getOrDefault(word, 0)) / (size + vocabulary.size())))
        .sum();
  }

  static Intent classify(String input) {
    return DELAY.score(input) > STATUS.score(input) ? DELAY : STATUS;
  }
}
