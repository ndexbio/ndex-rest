package org.ndexbio.rest.services.v3;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;

import jakarta.ws.rs.core.Response;
import org.ndexbio.common.models.dao.DAOFactory;
import org.ndexbio.common.models.dao.PurgeResult;
import org.ndexbio.common.models.dao.TrashDAO;
import org.ndexbio.common.models.dao.TrashRoot;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.model.exceptions.BadRequestException;
import org.ndexbio.model.exceptions.ForbiddenOperationException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.NdexStatus;
import org.ndexbio.model.object.User;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.services.AdminServiceV2;
import org.ndexbio.rest.services.NdexOpenFunction;
import org.ndexbio.rest.services.NdexService;
import org.ndexbio.server.migration.v3.NFSReIndexer;
import org.ndexbio.server.migration.v3.V3Migrator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.swagger.v3.oas.annotations.Operation;


@Path("/v3/admin")

public class AdminServiceV3 extends NdexService {
	private static volatile boolean migrationRun = false;

	public AdminServiceV3(@Context HttpServletRequest httpRequest) {
		super(httpRequest);
		// TODO Auto-generated constructor stub
	}
	
	@GET
	@PermitAll
	@NdexOpenFunction
	@Path("/status")
	@Produces("application/json")
	public NdexStatusV3 getStatus(
			@DefaultValue("short") @QueryParam("format") String format) throws NdexException, SQLException	{
		AdminServiceV2 adminService = new AdminServiceV2(this._httpRequest);
		NdexStatus base = adminService.getStatus(format);
		NdexStatusV3 status = new NdexStatusV3(base);

		Configuration config = Configuration.getInstance();
		String useKeycloak = config.getProperty("USE_KEYCLOAK_AUTHENTICATION");
		if ("true".equalsIgnoreCase(useKeycloak)) {
			String issuer = config.getProperty("KEYCLOAK_ISSUER");
			String clientId = config.getKeycloakClientId();
			String hostUri = config.getHostURI();
			if (issuer != null && !issuer.isBlank() && clientId != null && !clientId.isBlank()) {
				status.setOauthRegisterUrl(status.buildRegisterUrl(issuer, clientId, hostUri));
				status.setOauthResetUrl(status.buildResetUrl(issuer));
			}
		}

		return status;
	}
	
	
	@PUT
	@PermitAll
	@Path("user")
	@Produces("application/json")
	public void updatePassword(	
			@QueryParam("key") final String accessKey,
			User newUser
			) throws Exception {
		
		   String clientIp = this._httpRequest.getRemoteAddr();
	       String clientHostname = clientIp;
	        
		   //resolve host name
	        try {
	            InetAddress inetAddress = InetAddress.getByName(clientIp);
	            clientHostname = inetAddress.getHostName();
	            String hostStr = Configuration.getInstance().getProperty("ALLOWED_ADMIN_HOSTS");
				if (hostStr == null || hostStr.length() == 0)
					throw new NdexException(
							"ALLOWED_ADMIN_HOSTS property is not set in ndex.properties file. Please contact your system administrator.");
	            String[] hosts = hostStr.split("[,\\s]+");
	            boolean isAllowed = false;
	            for (String host : hosts)
                	isAllowed = isAllowed || host.equals(clientHostname);
	            if (!isAllowed)
	            	throw new UnauthorizedOperationException("Host " + clientHostname + " is not allowed to access this service.");
	            
	        } catch (UnknownHostException e) {
	            // Handle the exception
	            e.printStackTrace();
	        }
		
	        System.out.println("Update pswd requect from client with hostname: " + clientHostname);
	        
	    	if (accessKey == null || accessKey.length() == 0) {
				throw new BadRequestException("key is missing.");
			}
	    	
			String pswd = Configuration.getInstance().getSystemUserPassword();
			//getbase64 decoded password from the key
			String pwsd2 =new String(Base64.getDecoder().decode(accessKey));
			if ( !pswd.equals(pwsd2))
                throw new UnauthorizedOperationException("Access key is not valid.");
			
			
			
			//update user's password
			try (UserDAO dao = new UserDAO ()) {
				User u = dao.getUserByAccountName(newUser.getUserName(), true, false);
				dao.setNewPassword(u.getExternalId(),newUser.getPassword());
				dao.commit();
			}
	        
	    }

	@GET
	@NdexOpenFunction
	@Path("/migrate-v3")
	public Response runMigration(@QueryParam("priorityUserFile") final String priorityUserFile, @QueryParam("password") final String passwd) {
		if (!passwd.equals(Configuration.getInstance().getMigrationPassword())){
			return Response.status(401).entity("invalid migration password provided").build();
		}

		try (V3Migrator migrator = new V3Migrator(priorityUserFile)) {
			migrator.run();
			return Response.ok("Migration complete").build();
		} catch (Exception e) {
			return Response.serverError().entity(e.getMessage()).build();
		}
	}


	@GET
	@NdexOpenFunction
	@Path("/reindex-v3")
	public Response rerunIndex(@QueryParam("password") final String passwd) {
		if (!passwd.equals(Configuration.getInstance().getMigrationPassword())){
			return Response.status(401).entity("invalid migration password provided").build();
		}
		try (NFSReIndexer reIndexer = new NFSReIndexer()) {
			reIndexer.run();
			return Response.ok("Reindexing complete").build();
		} catch (Exception e) {
			return Response.serverError().entity(e.getMessage()).build();
		}
	}

	// ── trash retention ──────────────────────────────────────────────────────────────────────────

	private static final Logger retentionLog = LoggerFactory.getLogger(AdminServiceV3.class);

	/** Property holding the number of days an item stays in the trash before retention deletes it. */
	static final String TRASH_RETENTION_DAYS_PROP = "TrashRetentionDays";

	/** The retention window when {@value #TRASH_RETENTION_DAYS_PROP} is not set. */
	static final int DEFAULT_TRASH_RETENTION_DAYS = 30;

	static final String ALLOWED_ADMIN_HOSTS_PROP = "ALLOWED_ADMIN_HOSTS";

	/** How many trash roots one call purges unless told otherwise. */
	static final int DEFAULT_PURGE_LIMIT = 500;

	/**
	 * The configured retention window in days. Zero or less means retention is switched off.
	 *
	 * @throws NdexException when the property is set to something that is not a whole number. A sweep
	 *         must not guess at how long users were promised their trash would be kept.
	 */
	static int configuredTrashRetentionDays() throws NdexException {
		String raw = Configuration.getInstance().getProperty(TRASH_RETENTION_DAYS_PROP);
		if (raw == null || raw.isBlank())
			return DEFAULT_TRASH_RETENTION_DAYS;
		try {
			return Integer.parseInt(raw.trim());
		} catch (NumberFormatException e) {
			throw new NdexException(TRASH_RETENTION_DAYS_PROP + " in ndex.properties is not a whole number: '"
					+ raw + "'. Trash retention will not run until it is corrected.");
		}
	}

	/**
	 * Whether a request from {@code remoteAddr} comes from one of the hosts listed in
	 * {@code allowedHosts} (comma or whitespace separated names or addresses). The entry
	 * {@code localhost} matches any loopback address, IPv4 or IPv6.
	 */
	static boolean isAllowedAdminHost(String remoteAddr, String allowedHosts) {
		if (remoteAddr == null || allowedHosts == null || allowedHosts.isBlank())
			return false;
		InetAddress addr;
		try {
			addr = InetAddress.getByName(remoteAddr);   // an address literal: no lookup is made
		} catch (UnknownHostException e) {
			return false;
		}
		String[] hosts = allowedHosts.trim().split("[,\\s]+");
		// Cheap, exact matches first, so the common case never waits on a reverse DNS lookup.
		for (String host : hosts) {
			if (host.equals(remoteAddr) || host.equals(addr.getHostAddress())
					|| (host.equalsIgnoreCase("localhost") && addr.isLoopbackAddress()))
				return true;
		}
		String hostName = addr.getHostName();
		for (String host : hosts) {
			if (host.equalsIgnoreCase(hostName))
				return true;
		}
		return false;
	}

	/** Request header carrying the admin key. */
	static final String ADMIN_KEY_HEADER = "NDEx-Admin-Key";

	/**
	 * The admin key: the system password from ndex.properties, base64 encoded. It is the same key
	 * {@code PUT /v3/admin/user} and {@code GET /v3/user?fullrecord=true} accept, so an operator has
	 * one admin secret rather than one per endpoint.
	 */
	static String adminKey() {
		String systemPassword = Configuration.getInstance().getSystemUserPassword();
		if (systemPassword == null || systemPassword.isEmpty())
			return null;
		return Base64.getEncoder().encodeToString(systemPassword.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Lets a call through only when it presents the admin key and comes from the server itself (or
	 * another host listed in ALLOWED_ADMIN_HOSTS).
	 *
	 * <p>The key travels in a header, not in the query string, where it would be written to access
	 * logs. It cannot be the caller's own sign-in either: the "system user" in ndex.properties is a
	 * pair of configuration values, not an account anyone can sign in to.</p>
	 *
	 * <p>The host check has two parts because NDEx normally sits behind a reverse proxy. Behind a
	 * proxy on the same machine every request arrives from the loopback address, so the address alone
	 * would let the whole internet through. A request the proxy forwarded carries X-Forwarded-For; a
	 * scheduled job calling the server directly does not. So a forwarded request is never treated as
	 * local, whatever address it arrives from.</p>
	 */
	private void requireAdminKeyFromAllowedHost(String presentedKey) throws NdexException {
		String expectedKey = adminKey();
		if (presentedKey == null || presentedKey.isBlank())
			throw new UnauthorizedOperationException("The " + ADMIN_KEY_HEADER + " header is missing.");
		// Constant-time comparison, so the response time says nothing about how much of a guess matched.
		if (expectedKey == null || !MessageDigest.isEqual(
				expectedKey.getBytes(StandardCharsets.UTF_8), presentedKey.trim().getBytes(StandardCharsets.UTF_8)))
			throw new UnauthorizedOperationException("The admin key is not valid.");

		String allowedHosts = Configuration.getInstance().getProperty(ALLOWED_ADMIN_HOSTS_PROP);
		if (allowedHosts == null || allowedHosts.isBlank())
			throw new ForbiddenOperationException(ALLOWED_ADMIN_HOSTS_PROP
					+ " is not set in ndex.properties, so no host may run trash retention.");
		String forwardedFor = _httpRequest.getHeader("X-Forwarded-For");
		if (forwardedFor != null && !forwardedFor.isBlank())
			throw new ForbiddenOperationException("Trash retention cannot be run through a proxy. "
					+ "Call the server directly, from a host listed in " + ALLOWED_ADMIN_HOSTS_PROP + ".");
		if (!isAllowedAdminHost(_httpRequest.getRemoteAddr(), allowedHosts))
			throw new ForbiddenOperationException("Host " + _httpRequest.getRemoteAddr()
					+ " is not allowed to run trash retention. See " + ALLOWED_ADMIN_HOSTS_PROP + " in ndex.properties.");
	}

	private static int parseWholeNumber(String name, String raw) throws BadRequestException {
		try {
			return Integer.parseInt(raw.trim());
		} catch (NumberFormatException e) {
			throw new BadRequestException(name + " must be a whole number, got '" + raw + "'.");
		}
	}

	@POST
	@NdexOpenFunction   // not tied to a signed-in user: the admin key is checked below instead
	@Path("/trash/purge-expired")
	@Produces("application/json")
	@Operation(
			summary = "Trash retention: permanently delete items that have been in the trash too long",
			description = """
                          Permanently deletes every item, of every user, that has been in the trash longer than the
                          retention window, together with everything that went to the trash along with it. This is
                          the same deletion as DELETE /v3/files/trash/{uuid}, applied to each expired item in turn,
                          oldest first: network files are removed from disk as well, and anything inside a deleted
                          folder that has its own trash entry is moved to its owner's home folder instead.

                          The server never runs this by itself. It is meant to be called on a schedule, such as a
                          nightly cron job on the server; see docker/scripts/purge-expired-trash.sh.

                          Caller: whoever holds the admin key, calling the server directly from a host listed in
                          ALLOWED_ADMIN_HOSTS. The key is the base64 encoding of NdexSystemUserPassword from
                          ndex.properties, sent in the NDEx-Admin-Key header; it is the key PUT /v3/admin/user takes.
                          No sign-in is used. A request that reached the server through a reverse proxy is refused
                          even with the key, so the call has to be made on the server itself.

                          The retention window is TrashRetentionDays in ndex.properties, 30 days when it is not set.
                          Setting it to 0 switches retention off: the call then deletes nothing and says so.

                          Query Parameters:
                          - dryRun: Defaults to true. Nothing is deleted unless this is exactly "false"; a dry run
                            reports what a real run would delete.
                          - olderThanDays: Overrides the window for this call. It may only be longer than the
                            configured window, never shorter, so a mistyped value cannot delete anything early.
                          - limit: The most trash entries to delete in this call (default 500). A larger backlog
                            is worked off over several calls; the response says how many remain.

                          Each trash entry is deleted in its own transaction. An entry that fails is logged and
                          skipped, and the rest still run. An entry its owner restores while the sweep is running is
                          left alone.

                          Response body: counts of what was (or would be) deleted, and of what remains.

                          Response:
                          - 200 OK: The sweep ran, or was a dry run, or retention is switched off
                          - 400 Bad Request: A parameter is not valid, or olderThanDays is shorter than the configured window
                          - 401 Unauthorized: The admin key is missing or wrong
                          - 403 Forbidden: Not an allowed host, or the request came through a proxy
                          - 409 Conflict: Another sweep is already running
                          - 500 Internal Server Error: At least one entry could not be deleted; the body still
                            reports what was done
                          """
	)
	public Response purgeExpiredTrash(
			@HeaderParam(ADMIN_KEY_HEADER) final String adminKey,
			@QueryParam("olderThanDays") final String olderThanDaysParam,
			@QueryParam("limit") final String limitParam,
			@QueryParam("dryRun") final String dryRunParam) throws Exception {

		requireAdminKeyFromAllowedHost(adminKey);

		// Parsed by hand and strictly. Left to the framework, dryRun=flase would quietly become
		// false — a real, irreversible run — because anything that is not "true" parses as false.
		boolean dryRun;
		if (dryRunParam == null || dryRunParam.trim().equalsIgnoreCase("true"))
			dryRun = true;
		else if (dryRunParam.trim().equalsIgnoreCase("false"))
			dryRun = false;
		else
			throw new BadRequestException("dryRun must be true or false, got '" + dryRunParam + "'.");

		int limit = limitParam == null ? DEFAULT_PURGE_LIMIT : parseWholeNumber("limit", limitParam);
		if (limit < 1)
			throw new BadRequestException("limit must be at least 1.");

		Map<String, Object> summary = new LinkedHashMap<>();
		int retentionDays = configuredTrashRetentionDays();
		summary.put("enabled", retentionDays > 0);
		summary.put("dryRun", dryRun);
		if (retentionDays <= 0) {
			// Switched off in the configuration. Answer 200 so a scheduled call stays quiet.
			summary.put("message", TRASH_RETENTION_DAYS_PROP + " is " + retentionDays
					+ ": trash retention is switched off and nothing was deleted.");
			return Response.ok(summary).type("application/json").build();
		}

		int days = olderThanDaysParam == null ? retentionDays : parseWholeNumber("olderThanDays", olderThanDaysParam);
		if (days < retentionDays)
			throw new BadRequestException("olderThanDays (" + days + ") is shorter than the configured retention of "
					+ retentionDays + " days. A call can keep trash longer than " + TRASH_RETENTION_DAYS_PROP
					+ " but never delete it sooner; change the property to shorten retention.");

		Timestamp trashedBefore = Timestamp.from(Instant.now().minus(days, ChronoUnit.DAYS));
		summary.put("retentionDays", days);
		summary.put("trashedBefore", trashedBefore.toInstant().toString());

		DAOFactory daoFactory = Configuration.getInstance().getDAOFactory();
		int purgedRoots = 0, skipped = 0, failed = 0;
		int folders = 0, networks = 0, shortcuts = 0, released = 0;

		// Held for the whole sweep; released when this DAO's transaction ends, however it ends.
		try (TrashDAO sweepLock = daoFactory.getTrashDAO()) {
			if (!sweepLock.tryLockRetentionSweep()) {
				return Response.status(Response.Status.CONFLICT)
						.entity(new NdexException("A trash retention sweep is already running.").getNdexExceptionInJason())
						.type("application/json").build();
			}

			long expired;
			List<TrashRoot> roots;
			try (TrashDAO dao = daoFactory.getTrashDAO()) {
				expired = dao.countExpiredTrashRoots(trashedBefore);
				roots = dao.listExpiredTrashRoots(trashedBefore, limit);
			}
			summary.put("expiredRoots", expired);

			if (dryRun) {
				summary.put("wouldPurgeRoots", roots.size());
				summary.put("remainingExpiredRoots", expired);
				retentionLog.info("Trash retention dry run: {}", summary);
				return Response.ok(summary).type("application/json").build();
			}

			for (TrashRoot root : roots) {
				try {
					PurgeResult result;
					// One transaction per root: a failure costs that root only, and what is already
					// purged stays purged, so a later run simply carries on from where this one stopped.
					try (TrashDAO dao = daoFactory.getTrashDAO()) {
						result = dao.purgeExpiredTrashRoot(root, trashedBefore);
						dao.commit();
					}
					if (result == null) {
						skipped++;   // restored or purged by its owner since it was listed
						continue;
					}
					purgedRoots++;
					folders += result.purged().folders().size();
					networks += result.purged().networks().size();
					shortcuts += result.purged().shortcuts().size();
					released += result.released().size();
					finishPurge(root.id(), result);
				} catch (Exception e) {
					failed++;
					retentionLog.error("Trash retention could not purge {} {} of user {}",
							root.type(), root.id(), root.ownerId(), e);
				}
			}

			long remaining;
			try (TrashDAO dao = daoFactory.getTrashDAO()) {
				remaining = dao.countExpiredTrashRoots(trashedBefore);
			}
			summary.put("purgedRoots", purgedRoots);
			summary.put("purgedFolders", folders);
			summary.put("purgedNetworks", networks);
			summary.put("purgedShortcuts", shortcuts);
			summary.put("releasedNetworks", released);
			summary.put("skippedRoots", skipped);
			summary.put("failedRoots", failed);
			summary.put("remainingExpiredRoots", remaining);
			sweepLock.commit();
		}

		retentionLog.info("Trash retention sweep: {}", summary);
		// A failed root is reported as a server error so whatever scheduled the call notices; the
		// body still says what was done.
		return Response.status(failed > 0 ? Response.Status.INTERNAL_SERVER_ERROR : Response.Status.OK)
				.entity(summary).type("application/json").build();
	}

}
