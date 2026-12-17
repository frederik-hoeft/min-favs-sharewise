package de.hsh.favs.sharewise.testsupport.e2e;

import de.hsh.favs.sharewise.ShareWiseApplication;
import java.util.List;

/** Modulith default for per-scenario committed-workflow fixtures. */
public abstract class E2ETestBase extends E2EContextTestBase {

    protected E2ETestBase() {
        super(ShareWiseApplication.class, List.of("classpath:db/migration"));
    }
}
