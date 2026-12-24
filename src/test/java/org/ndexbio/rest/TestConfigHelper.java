package org.ndexbio.rest;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;

/**
 * Test utility for initializing the Configuration singleton from test classes
 * outside the org.ndexbio.rest package.
 */
public class TestConfigHelper {

    public static void initIfNeeded() throws Exception {
        if (Configuration.getInstance() != null) return;
        File tmpDir = Files.createTempDirectory("ndex-test").toFile();
        Configuration.reCreateInstance(writeConfig(tmpDir).getAbsolutePath());
    }

    /**
     * Replaces the Configuration singleton with one whose NdexRoot is {@code ndexRoot}, until the
     * returned handle is closed. For a test that stores files under {@code <NdexRoot>/data} and has
     * to know that nothing else is in it; {@link #initIfNeeded()} keeps a root it did not choose.
     *
     * <p>Close the handle in the test's teardown, before {@code ndexRoot} is deleted. Closing it
     * closes the temporary Configuration, whose Solr client holds threads, and puts back the
     * instance that was there before, null included. A test that left its own instance in place
     * would leak those threads, and leave every later test class a singleton that points at a
     * directory which no longer exists.</p>
     *
     * <p>Creating the Configuration creates {@code <NdexRoot>/data}. Its DAO factory is the real
     * one, so the test sets its own as usual; the factory goes when the handle is closed.</p>
     */
    public static AutoCloseable replaceNdexRoot(File ndexRoot) throws Exception {
        Configuration previous = Configuration.getInstance();
        Configuration temporary = Configuration.reCreateInstance(writeConfig(ndexRoot).getAbsolutePath());
        return () -> {
            try {
                temporary.close();
            } finally {
                Configuration.setInstance(previous);
            }
        };
    }

    private static File writeConfig(File ndexRoot) throws IOException {
        File configFile = new File(ndexRoot, "ndex.properties");
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(configFile))) {
            bw.write("NdexDBURL=somedburl\nNdexSystemUser=sysuser\nNdexSystemUserPassword=hithere\n");
            bw.write("NdexRoot=" + ndexRoot.getAbsolutePath() + "\nHostURI=http://localhost\n");
            bw.write("NDEX_KEY=effggekk\nDOI_CREATOR=CqmUkFe5kW5sJVMKNQYYLg==\n");
            bw.append("MigrationPassword=migration\n");

        }
        return configFile;
    }
}
