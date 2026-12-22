package live.tomato;

/** Launch this class from IntelliJ for a local demo with ephemeral credentials. */
public class LocalTomato {
  public static void main(String[] args) {
    Tomato.main(new String[] {"--spring.profiles.active=local"});
  }
}
