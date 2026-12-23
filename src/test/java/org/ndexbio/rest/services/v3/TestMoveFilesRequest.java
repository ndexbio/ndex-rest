package org.ndexbio.rest.services.v3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Map;
import java.util.UUID;

import org.junit.Test;
import org.ndexbio.model.object.FileType;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * How the body of {@code POST /v3/batch/files/move} is read (issue #234).
 *
 * <p>{@code targetFolder} is read through a method of the class and not straight into its UUID
 * field, so that an empty string can be told from null. These tests hold that to the one
 * difference it is meant to make. Each value is also read into {@link PlainField}, which is the
 * class as it was, and the two must agree on everything but the empty string.</p>
 */
public class TestMoveFilesRequest {

    private static final UUID FOLDER = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID FILE = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
    private static final String FILES = "\"files\":{\"" + FILE + "\":\"FOLDER\"}";

    /** The body as the class read it before: {@code targetFolder} set straight into a UUID field. */
    public static class PlainField {
        public UUID targetFolder;
        public Map<UUID, FileType> files;
    }

    private static MoveFilesRequest read(String json) throws Exception {
        return new ObjectMapper().readValue(json, MoveFilesRequest.class);
    }

    private static PlainField readPlain(String json) throws Exception {
        return new ObjectMapper().readValue(json, PlainField.class);
    }

    private static String withTarget(String text) {
        return "{\"targetFolder\":\"" + text + "\"," + FILES + "}";
    }

    /** The two ways to ask for the top level. Neither is an empty string. */
    @Test
    public void testNullAndLeftOut_areANullTargetThatIsNotBlank() throws Exception {
        for (String body : new String[] { "{\"targetFolder\":null," + FILES + "}", "{" + FILES + "}" }) {
            MoveFilesRequest request = read(body);

            assertNull(body, request.getTargetFolder());
            assertFalse(body, request.hasBlankTargetFolder());
            assertEquals(body, Map.of(FILE, FileType.FOLDER), request.getFiles());
        }
    }

    /**
     * The one difference. A UUID field reads an empty string as null and says nothing, which is
     * why the route could not tell it from a request for the top level. The last value is a tab
     * and a line feed, written as JSON escapes.
     */
    @Test
    public void testEmptyString_isReportedWhereAUuidFieldReadsNull() throws Exception {
        for (String empty : new String[] { "", "   ", "\\t\\n" }) {
            assertNull("a UUID field reads \"" + empty + "\" as null", readPlain(withTarget(empty)).targetFolder);

            MoveFilesRequest request = read(withTarget(empty));

            assertTrue("\"" + empty + "\"", request.hasBlankTargetFolder());
            assertNull(request.getTargetFolder());
        }
    }

    /**
     * A UUID is read as a UUID field reads it: as written, with spaces around it, and in the
     * 24-character Base64 form Jackson also takes.
     */
    @Test
    public void testAUuid_isReadAsAUuidFieldReadsIt() throws Exception {
        for (String text : new String[] { FOLDER.toString(), "  " + FOLDER + " ", "qqqqqqqqqqqqqqqqqqqqqg==" }) {
            UUID asAField = readPlain(withTarget(text)).targetFolder;
            assertNotNull("a UUID field reads \"" + text + "\"", asAField);

            MoveFilesRequest request = read(withTarget(text));

            assertEquals("\"" + text + "\"", asAField, request.getTargetFolder());
            assertFalse(request.hasBlankTargetFolder());
        }
    }

    /**
     * Text that is not a UUID fails while the body is read, as it does for a UUID field. The last
     * value is one {@code UUID.fromString} takes and Jackson does not, which is why the class does
     * not parse the text with it.
     */
    @Test
    public void testNotAUuid_failsToReadAsItDoesForAUuidField() throws Exception {
        for (String text : new String[] { "not-a-uuid", "home", "1-2-3-4-5" }) {
            try {
                readPlain(withTarget(text));
                fail("a UUID field read \"" + text + "\"");
            } catch (JsonMappingException expected) {
                // the body cannot be read
            }
            try {
                read(withTarget(text));
                fail("\"" + text + "\" was read as a targetFolder");
            } catch (JsonMappingException expected) {
                // the body cannot be read
            }
        }
    }

    /** A request built in Java and written out has the two fields of the body and no other. */
    @Test
    public void testWrittenOut_hasOnlyTheFieldsOfTheBody() throws Exception {
        MoveFilesRequest request = new MoveFilesRequest();
        request.setTargetFolder(FOLDER);
        request.setFiles(Map.of(FILE, FileType.FOLDER));

        String json = new ObjectMapper().writeValueAsString(request);

        assertEquals("{\"targetFolder\":\"" + FOLDER + "\",\"files\":{\"" + FILE + "\":\"FOLDER\"}}", json);
        assertEquals(FOLDER, read(json).getTargetFolder());
    }
}
