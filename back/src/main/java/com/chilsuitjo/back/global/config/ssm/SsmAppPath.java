package com.chilsuitjo.back.global.config.ssm;

import java.util.Set;
import org.springframework.boot.context.properties.bind.Binder;

/**
 * Parameter Store path that the prod profile reads its app settings from.
 *
 * <p>The same image and prod profile run in production and in the isolated performance environment.
 * Production keeps {@link #PROD}; the performance environment sets {@code app.ssm.app-path}
 * (environment variable {@code APP_SSM_APP_PATH}) to {@link #PERF}. Any other value stops startup,
 * and nothing falls back from one path to the other: a path is read whole or startup fails. When
 * the setting is absent the path is {@link #PROD}, so a performance instance that forgets it asks
 * for the production path and its role's explicit deny stops it.
 *
 * <p>Give the path only as an environment variable or a command line argument. The import is
 * resolved while config files are still being read, so a value placed in a later file (an external
 * {@code config/} profile file, for example) may not be seen here; {@code SsmProdSettingsGuard}
 * then stops startup because the final value differs from the path that was read.
 */
final class SsmAppPath {

  static final String PROPERTY = "app.ssm.app-path";
  static final String PROD = "/homestamp/prod/app/";
  static final String PERF = "/homestamp/perf/app/";

  private static final Set<String> ALLOWED = Set.of(PROD, PERF);

  private SsmAppPath() {}

  static String resolve(Binder binder) {
    String path = binder.bind(PROPERTY, String.class).orElse(PROD);
    if (!ALLOWED.contains(path)) {
      // The value is not echoed: it came from outside and is not one of the two known paths.
      throw new SsmConfigException(PROPERTY + "는 " + PROD + " 또는 " + PERF + "만 쓸 수 있다");
    }
    return path;
  }
}
