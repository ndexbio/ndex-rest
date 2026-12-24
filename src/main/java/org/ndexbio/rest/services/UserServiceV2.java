/**
 * Copyright (c) 2013, 2016, The Regents of the University of California, The Cytoscape Consortium
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its contributors
 *    may be used to endorse or promote products derived from this software
 *    without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
 * FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
 * DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
 * SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
 * CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
 * OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
 * OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 *
 */
package org.ndexbio.rest.services;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;

import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.common.models.dao.NetworkDAO;
import org.ndexbio.common.networkset.NetworkSetFolderServiceImpl;
import org.ndexbio.common.models.dao.postgresql.PostgresNetworkDAO;
import org.ndexbio.common.models.dao.postgresql.RequestDAO;
import org.ndexbio.common.models.dao.postgresql.UserDAO;
import org.ndexbio.common.solr.SolrObjectFactory;
import org.ndexbio.common.solr.UserIndexManager;
import org.ndexbio.common.util.Util;
import org.ndexbio.model.exceptions.DuplicateObjectException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.MembershipRequest;
import org.ndexbio.model.object.NetworkSet;
import org.ndexbio.model.object.PermissionRequest;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.Request;
import org.ndexbio.model.object.RequestType;
import org.ndexbio.model.object.ResponseType;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.NetworkSummary;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.filters.BasicAuthenticationFilter;
import org.ndexbio.rest.helpers.AmazonSESMailSender;
import org.ndexbio.rest.helpers.Security;
import org.ndexbio.security.LDAPAuthenticator;
import org.ndexbio.security.OAuthAuthenticator;
import org.ndexbio.task.NdexServerQueue;
import org.ndexbio.task.SolrIndexScope;
import org.ndexbio.task.SolrTaskRebuildNetworkIdx;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.google.common.base.Preconditions;
import com.google.common.base.Strings;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.ws.rs.Consumes;

@Path("/v2/user")
public class UserServiceV2 extends NdexService {

	/** Mirrors NetworkSetServiceV2's preamble: these reads are a folder-backed compatibility shim. */
	private static final String FOLDER_BACKED_NETWORKSET_DESC =
			"DEPRECATED compatibility endpoint. The NDEx network set feature is retired. Every legacy "
			+ "network set has been migrated to a **folder** with the same UUID, so a network set id is a "
			+ "folder id. This endpoint lists the user's v3 folders and maps them onto the legacy "
			+ "NetworkSet representation, so existing v2 clients keep working unchanged. Use the v3 API "
			+ "functions to access these folders: GET /v3/users/{userid}/home and the /v3/files/folders "
			+ "endpoints.";


	private final SolrObjectFactory solrObjectFactory;

	/**************************************************************************
	 * Injects the HTTP request into the base class to be used by
	 * getLoggedInUser().
	 * 
	 * @param httpRequest
	 *            The HTTP request injected by RESTEasy's context.
	 **************************************************************************/
	public UserServiceV2(@Context HttpServletRequest httpRequest) {
		super(httpRequest);
		this.solrObjectFactory = Configuration.getInstance().getSolrObjectFactory();
	}
	
	/**************************************************************************
	 * Creates a user. (1.0-snapshot)
	 * 
	 * @param newUser
	 *            The user to create.
	 * @return The new user's profile.
	 * @throws Exception 
	 **************************************************************************/
	/*
	 * refactored to accommodate non-transactional database operations
	 */
	@GET
	@PermitAll
	@Path("/{userid}/verification")
	@Operation(summary = "Verify a User", description = "Verify the given user with UUID and verificationCode.")
	@NdexOpenFunction
	@Produces("text/plain")
	@ApiResponse(responseCode = "200", description = "The account was verified")
	@ApiResponse(responseCode = "500", description = "Server error")
	@ApiResponse(responseCode = "503", description = "Search service unavailable; retry later")
	public static String verifyUser(@PathParam("userid") String userUUID,
					@QueryParam("verificationCode") String verificationCode		
			)
			throws Exception {

		if ( verificationCode == null || verificationCode.length()== 0) 
			throw new IllegalArgumentException("Parameter verificationCode can not be empty");
		
		try (UserDAO userdao = new UserDAO()){
			UUID userId = UUID.fromString(userUUID);
			String returnMessage = userdao.verifyUser(userId, verificationCode);
			User u = userdao.getUserById(userId, true,false);
			UserIndexManager mgr = Configuration.getInstance().getSolrObjectFactory().getUserIndexManager();
			mgr.addUser(userUUID, u.getUserName(), u.getFirstName(), u.getLastName(), u.getDisplayName(),
					u.getDescription());
			userdao.commit();
			return // userdao.getUserById(UUID.fromString(userUUID)); 
					returnMessage;
			//"User account " + accountName + " has been activated.";
		}
	}

	@POST
	@PermitAll
	@Operation(summary = "Create User", description = "Create a new user based on a JSON object specifying username, password, and emailAddress.")
	@Produces("text/plain")
	@Consumes("application/json")
	@ApiResponse(responseCode = "201", description = "The user was created; the body holds its URL")
	@ApiResponse(responseCode = "202", description = "The user was created and must verify their email address before signing in")
	@ApiResponse(responseCode = "500", description = "Server error")
	@ApiResponse(responseCode = "503", description = "Search service unavailable; retry later")
	public Response createUser(final User newUser, 
			@QueryParam("idtoken") String id_token)
			throws Exception {
		
		//check if we need to create user from OAuth.
		if ( id_token !=null && getOAuthAuthenticator() != null) {
			User user = createUserFromIdToken (newUser, id_token, getOAuthAuthenticator());
			if ( user.getExternalId() != null) {
				  URI l = new URI (Configuration.getInstance().getHostURI()  + 
				            Configuration.getInstance().getRestAPIPrefix()+"/user/"+ user.getExternalId());

				  return Response.created(l).entity(l).build();
				} 
		}
		
		//Basic user creation.
		if ( newUser.getUserName().indexOf(":")>=0) {
			throw new NdexException("User account name can't have \":\" in it.");
		}
		
		//verify against AD if AD authentication is defined in the configure file
		if( Configuration.getInstance().getUseADAuthentication()) {
			LDAPAuthenticator authenticator = BasicAuthenticationFilter.getLDAPAuthenticator();
			if (!authenticator.authenticateUser(newUser.getUserName(), newUser.getPassword()) ) {
				throw new UnauthorizedOperationException("Only valid AD users can have an account in NDEx.");
			}
			newUser.setPassword(Security.generateLongPassword());
		}
		

		try (UserDAO userdao = new UserDAO()){
			
			newUser.setUserName(newUser.getUserName().toLowerCase());

			String needVerify = Configuration.getInstance().getProperty("VERIFY_NEWUSER_BY_EMAIL");

			String verificationCode =  ( needVerify !=null && needVerify.equalsIgnoreCase("true"))?
					Security.generateVerificationCode() : null;
			
			User user = userdao.createNewUser(newUser, verificationCode);
			UUID newUserUUID = user.getExternalId();
			
			if ( verificationCode == null) {
				UserIndexManager mgr = solrObjectFactory.getUserIndexManager();
				mgr.addUser(user.getExternalId().toString(), user.getUserName(), user.getFirstName(),
						user.getLastName(), user.getDisplayName(), user.getDescription());
			}
			
			userdao.commit();
			

			if ( verificationCode != null ) {  // need to email the verification code.			
				
				//Reading in the email template
				String emailTemplate = Util.readFile(Configuration.getInstance().getNdexRoot() + "/conf/Server_notification_email_template.html");
				
				// construct the URL for the verification rest service:
				
				String protocal = this._httpRequest.getHeader("x-forwarded-proto");
				if ( protocal ==null)
					protocal = this._httpRequest.getScheme();
				
				String forwardedHost = this._httpRequest.getHeader("x-forwarded-host");
				if ( forwardedHost == null) {
					forwardedHost = this._httpRequest.getServerName();
					int port = this._httpRequest.getServerPort();
					forwardedHost += port + "/ndexbio-rest/";
				} else 
					forwardedHost += "/rest/";
				
				String restURL  = Configuration.getInstance().getHostURI()  + 
			            Configuration.getInstance().getRestAPIPrefix()+"/user/" + user.getExternalId().toString() 
						+ "/verification?verificationCode=" + verificationCode;
						
						
					/*	protocal + "://" + forwardedHost+ "user/" + user.getExternalId().toString() 
						+ "/verify/" + verificationCode; */
						
			
		        // Now set the actual message
		        String userNameStr = (user.getFirstName()!=null ? user.getFirstName(): "") + " "+ 
		        		  (user.getLastName() !=null ? user.getLastName() : "");
		        String messageBody = "Dear " + userNameStr + ",<br>" + 
		        		  	"Thank you for registering an NDEx account.\n" + 
		        		  	"Please click the link below to confirm your email address and start using NDEx now!<br>" +
		        		  	"You can also copy and paste the link in a new browser window. "+
		        		  	"Please note that you have 24 hours to complete the registration process.<br>" +

							restURL;
							
		        String htmlEmail = emailTemplate.replaceFirst("%%____%%", java.util.regex.Matcher.quoteReplacement(messageBody)) ;
		        
		        AmazonSESMailSender.getInstance().sendEmail(newUser.getEmailAddress(), htmlEmail, "Verify Your New NDEx Account", "html");
			/*	Email.sendHTMLEmailUsingLocalhost(Configuration.getInstance().getProperty("Feedback-Email"),
						newUser.getEmailAddress(),
						"Verify Your New NDEx Account",
						htmlEmail); */

				
				user.setExternalId(null);
			}	
			
			if ( user.getExternalId() != null) {
			  URI l = new URI (Configuration.getInstance().getHostURI()  + 
			            Configuration.getInstance().getRestAPIPrefix()+"/user/"+ user.getExternalId());

			  return Response.created(l).entity(l).build();
			} 
			
			String url = Configuration.getInstance().getHostURI()  + 
		            Configuration.getInstance().getRestAPIPrefix()+"/user?username=" + URLEncoder.encode(newUser.getUserName().toLowerCase(), "UTF-8");
			URI l = new URI (Configuration.getInstance().getHostURI()  + 
			            Configuration.getInstance().getRestAPIPrefix()+"/user/"+ newUserUUID);

			return Response.accepted(l).location(new URI (url)).header("Access-Control-Expose-Headers", "Location").build();
		} 
	}
	

	public static User createUserFromIdToken(User tmpUser, String idTokenString , OAuthAuthenticator authenticator) throws Exception {

			  // Get profile information from payload
			  User newUser =  authenticator.generateUserFromToken(tmpUser, idTokenString) ;
			  
			  String newPassword = Security.generatePassword();
			  newUser.setPassword(newPassword);	
			  
			  try (UserDAO userdao = new UserDAO()){
					
					User user = userdao.createNewUser(newUser, null);
					
					UserIndexManager mgr = Configuration.getInstance().getSolrObjectFactory().getUserIndexManager();
					mgr.addUser(user.getExternalId().toString(), user.getUserName(), user.getFirstName(),
							user.getLastName(), user.getDisplayName(), user.getDescription());

					userdao.commit();
					String emailTemplate = Util.readFile(Configuration.getInstance().getNdexRoot() + "/conf/Server_notification_email_template.html");

					String messageBody = "Dear "+ newUser.getFirstName() + " "+ newUser.getLastName() +
							   ",<p>NDEx has created your new account using the Google email address you chose.<p>"
							   + "To Sign In to your NDEx Account, visit http://ndexbio.org/#signIn and click the \"Sign In / Sign up with Google\" button.<p>"+
							   "Although you won't need to input your username and password when signing in, you might still need your credentials for"
							   + " other purposes such as programmatic access to the NDEx REST API:<p>Your username is: " + newUser.getUserName()
					  + "<br>Your password is: " + newUser.getPassword() + 
					  "<p>Please save this email for future reference as you may need your password if you plan on using NDEx programmatically rather than via our web user interface.<p>Thanks for using NDEx!";
				
			        String htmlEmail = emailTemplate.replaceFirst("%%____%%", java.util.regex.Matcher.quoteReplacement(messageBody)) ;

					
					AmazonSESMailSender.getInstance().sendEmail(newUser.getEmailAddress(), htmlEmail, "Your New NDEx Account Has Been Created", "html");
					return user;
			  }
	
			
	}
	
	
	/**************************************************************************
	 * Gets a user by accountName. 
	 * 
	 * @param accountName
	 *            The accountName of the user.
	 * @throws IllegalArgumentException
	 *             Bad input.
	 * @throws NdexException
	 *             Failed to change the password in the database.
	 * @throws SQLException 
	 * @throws IOException 
	 * @throws JsonMappingException 
	 * @throws JsonParseException 
	 **************************************************************************/
	@GET
	@PermitAll
	@Path("")
	@Operation(summary = "Get User By userName or email", description = "Return the user corresponding to the provided user name.")
	@Produces("application/json")
	public User getUserByAccountNameOrAuthenticatUser(
			@QueryParam("username") /*@Encoded*/ final String accountName,
			@QueryParam("email") final String emailAddress,
			@QueryParam("valid") final String booleanStr
			)
			throws IllegalArgumentException, NdexException, SQLException, JsonParseException, JsonMappingException, IOException {

		if ( booleanStr!=null) {
			if ( !booleanStr.toLowerCase().equals("true"))
				throw new IllegalArgumentException("The 'valid' parameter must be set to 'true'.");
			return authenticateUser();
		}
		
		if ( accountName == null || accountName.length() == 0) {
			// check by email
			if ( emailAddress == null || emailAddress.length() == 0)
			  throw new IllegalArgumentException("parameter username or email is required in the URL.");
			
			try (UserDAO dao = new UserDAO()){
				final User user = dao.getUserByEmail(emailAddress.toLowerCase(),false);
				return user;
			}
		}
		try (UserDAO dao = new UserDAO()){
			
			final User user = dao.getUserByAccountName(accountName.toLowerCase(),false,
					getLoggedInUser() !=null && getLoggedInUser().getUserName().equalsIgnoreCase(accountName));
			return user;
		} 
		
	}
		
	/**************************************************************************
	 * Gets a user by UUID  
	 * 
	 * @param userId
	 *            The UUID of the user.

	 **************************************************************************/
	@GET
	@PermitAll
	@Path("/{userid}")
	@Operation(summary = "Get User By UUID", description = "Returns the user JSON object corresponding to the user’s UUID provided in the userid route parameter.")
	@Produces("application/json")
	public User getUserByUUID(@PathParam("userid") final String userIdStr)
			throws IllegalArgumentException, NdexException, JsonParseException, JsonMappingException, SQLException, IOException {
		
		UUID userUUID = UUID.fromString(userIdStr);
		if ( getLoggedInUserId() != null && getLoggedInUserId().equals(userUUID))
			return getLoggedInUser();
		
		try (UserDAO dao = new UserDAO() ){
			final User user = dao.getUserById(userUUID,true,false);
			return user;	
		} 
		
	}	
	

	private User authenticateUser()
			throws UnauthorizedOperationException {
		       
		User u = this.getLoggedInUser(); 
		if ( u == null ) {
			throw new UnauthorizedOperationException("Unauthorized user.");
		}	
		
		return this.getLoggedInUser();
	}
	


	
	/**************************************************************************
	 * Changes a user's password.
	 * 
	 * @param userId
	 *            The user ID.
	 * @param password
	 *            The new password.
	 * @throws Exception 

	 **************************************************************************/
	
	@PUT
	@Path("/{userid}/password")
	@Operation(summary = "Change Password", description = "Changes the authenticated user's password to the new password in the PUT body.")
//	@Consumes(MediaType.APPLICATION_JSON)
	@PermitAll
	@Produces("application/json")
	public void changePassword(
				@PathParam("userid") final String userId,
				@QueryParam("forgot") String booleanStr,
				String password)
			throws Exception {
		
		
//		logger.info("[start: Changing password for user {}]", getLoggedInUser().getUserName() );
		
		if( Configuration.getInstance().getUseADAuthentication()) {
			//logger.warn("[end: Changing password not allowed for AD authentication method]");
			throw new UnauthorizedOperationException("Emailing new password is not allowed when using AD authentication method");
		}
		
		UUID userUUID = UUID.fromString(userId);

		if ( booleanStr == null) {
			UUID loggedInUserId = getLoggedInUserId() ;
			if (loggedInUserId == null)
				throw new UnauthorizedOperationException("Only authenticated users can their change passwords.");
			if (!userUUID.equals(loggedInUserId))
				throw new UnauthorizedOperationException("Updating other user's password is not allowed.");
			Preconditions.checkArgument(!Strings.isNullOrEmpty(password), 
					"A password is required");
			
			try (UserDAO dao = new UserDAO ()) {
				dao.setNewPassword(loggedInUserId,password);
				dao.commit();
			}
		} else  {
			if ( !booleanStr.toLowerCase().equals("true"))
				throw new IllegalArgumentException("Value of parameter forgot can only be true.");
			emailNewPassword(userUUID);
			return;
		}

		
	}


	/**************************************************************************
	 * Deletes a user.
	 * @throws Exception 
	 **************************************************************************/
	@DELETE
	@Path("/{userid}")
	@Operation(summary = "Delete User", description = "Deletes the authenticated user, removing any other objects in the database that depend on the user. "
			+ "A user who owns a network cannot be deleted: the request answers 500 with the message \"Cannot orphan networks\". "
			+ "A request sent while a network is being transferred to the user waits for that transfer to finish, and is then refused for the same reason.")
	@Produces("application/json")

	@ApiResponse(responseCode = "204", description = "The user was deleted")
	@ApiResponse(responseCode = "500", description = "Server error")
	@ApiResponse(responseCode = "503", description = "Search service unavailable; retry later")
	public void deleteUser(@PathParam("userid") final String userIdStr)
			throws Exception {

		UUID userId = UUID.fromString(userIdStr);
		if ( !userId.equals(getLoggedInUserId()) )
			throw new NdexException ("An authenticated user can only delete himself.");
		try (UserDAO dao = new UserDAO()) {
			dao.deleteUserById(getLoggedInUser().getExternalId());
			UserIndexManager mgr = solrObjectFactory.getUserIndexManager();
			mgr.deleteUser(getLoggedInUser().getExternalId().toString());
			dao.commit();
	//		logger.info("[end: User {} deleted]", getLoggedInUser().getUserName());
		} 
	}

	/**************************************************************************
	 * Emails the user a new randomly generated password.
	 * 
	 * @param user
	 *            should be the current authenticated user.
	 * @throws Exception 
	 **************************************************************************/

	private static void emailNewPassword( UUID userId)
			throws Exception {
		
		if( Configuration.getInstance().getUseADAuthentication()) {
			throw new UnauthorizedOperationException("Emailing new password is not allowed when using AD authentication method");
		}
	
		try (UserDAO dao = new UserDAO ()){

			String newPasswd = dao.setNewPassword(userId,null);

			dao.commit();
			
			User u = dao.getUserById(userId, true,true);

			String emailTemplate = Util.readFile(Configuration.getInstance().getNdexRoot() + "/conf/Server_notification_email_template.html");

			String messageBody = "Dear " + u.getFirstName() + " " + u.getLastName()+ 
	        		",<p>your NDEx Account password has been reset.<p>Your username is: " + u.getUserName() + 
	        		"<br>Your new password is: " + newPasswd + "<br>Your email address on file is: " + u.getEmailAddress() +
    				"<p>If you didn't request to reset your password, please contact us at support@ndexbio.org immediately.<p>" + 
    				"Thanks for using NDEx!";
			
	        String htmlEmail = emailTemplate.replaceFirst("%%____%%", java.util.regex.Matcher.quoteReplacement(messageBody)) ;
	        
	        AmazonSESMailSender.getInstance().sendEmail(u.getEmailAddress(),
	        		htmlEmail, "Your NDEx Password Has Been Reset", "html");

		}
	}



	/**************************************************************************
	 * Updates a user.
	 * 
	 * @param updatedUser
	 *            The updated user information.
	 * @throws Exception 

	 **************************************************************************/
	@PUT
	@Path("/{userid}")
	@Operation(summary = "Update User", description = "Updates the authenticated user based on the serialized user object in the PUT data.")
	@Produces("application/json")

	@ApiResponse(responseCode = "204", description = "The user was updated")
	@ApiResponse(responseCode = "500", description = "Server error")
	@ApiResponse(responseCode = "503", description = "Search service unavailable; retry later")
	public void updateUser(@PathParam("userid") final String userId, final User updatedUser)
			throws Exception {
		
		String newEmail = updatedUser.getEmailAddress();
		Preconditions.checkArgument(UUID.fromString(userId).equals(updatedUser.getExternalId()), 
				"UUID in updated user data doesn't match user ID in the URL.");
		Preconditions.checkArgument(updatedUser.getExternalId().equals(getLoggedInUserId()), 
				"UUID in URL doesn't match the user ID of the signed in user's.");
		Preconditions.checkArgument(null != newEmail && 
				newEmail.length()>=6, 
				"A valid email address is required.");
		
		
		
		if ( Configuration.getInstance().getUseADAuthentication()) {
			if ( !updatedUser.getUserName().equals(getLoggedInUser().getUserName())) {
				throw new UnauthorizedOperationException(
						"Updating accountName is not allowed when NDEx server is running on AD authentication.");
			}
		}
		
		String oldEmail = getLoggedInUser().getEmailAddress();
		
		try (UserDAO dao = new UserDAO ()){
			User user = dao.updateUser(updatedUser, getLoggedInUser().getExternalId());
			UserIndexManager mgr = solrObjectFactory.getUserIndexManager();
			// check if email address has been changed.
			if( !oldEmail.equals(newEmail)) {
				// check if other user with the same email address exists.	
                    User u = dao.getUserByEmail(newEmail, false);
				if (u != null && !u.getExternalId().equals(user.getExternalId())) {
					throw new NdexException("User with email address " + newEmail + " already exists.");
				}
				//check if there are any account using the new email address
				try { 
					u = dao.getUserByAccountName(newEmail, false, false);					
				    if (u != null && !u.getExternalId().equals(user.getExternalId())) {
					   throw new NdexException("User with account name " + newEmail + " already exists.");
				     }
				} catch (ObjectNotFoundException e) {   
					// do nothing. It is expected that the account name is not found.
				}
			}					
			mgr.updateUser(userId, user.getUserName(), user.getFirstName(), user.getLastName(), user.getDisplayName(), user.getDescription());
			dao.commit();
			
			if ( !oldEmail.equals(newEmail)) {
				String emailTemplate = Util.readFile(Configuration.getInstance().getNdexRoot() + "/conf/Server_notification_email_template.html");

				String messageBody = "Dear " + user.getFirstName() + " " + user.getLastName()+ 
		        		",<p>We are sending this message to let you know that the email address associated to your NDEx Account \"" + user.getUserName() + 
		        		"\" has been changed. The new email address associated to your account is: " + updatedUser.getEmailAddress() + 
		        		".<p>If you didn't request this change, please contact us immediately using the link below." + 
		        		"<p>Thanks for using NDEx!";
				
		        String htmlEmail = emailTemplate.replaceFirst("%%____%%", java.util.regex.Matcher.quoteReplacement(messageBody)) ;
		        
		        AmazonSESMailSender.getInstance().sendEmail(oldEmail,
		        		htmlEmail, "The Email Address Associated to Your NDEx Account Was Changed", "html");
			}
		}
		
		
	}
	
	@GET
	@Path("/{userid}/membership")
	@Deprecated
	@Operation(summary = "Get User's Membership (REMOVED)", description = GROUPS_REMOVED_DESC, deprecated = true)
	@Produces("application/json")
	public Map<String,String> getMembershipInfo(
				@PathParam("userid") final String userIdStr,
			    @QueryParam("groupid") String groupIdStr,
			    @QueryParam("type") String membershipType,
				@DefaultValue("0") @QueryParam("start") int skipBlocks,
				@DefaultValue("100") @QueryParam("size") int blockSize
				) {
		throw notImplemented("The NDEx group feature has been removed.");
	}
	
	/* to be deleted. This is a function specific for web-app. It seems that it is no-longer needed by web-app */
	@Deprecated
	@GET
	@Path("/{userid}/permission")
	@Operation(summary = "Get User's Network Permission (DEPRECATED)", description = "Get the type(s) of permission assigned to the authenticated user for the specified network. This endpoint is deprecated and will be removed in a future version.", deprecated = true)
	@Produces("application/json")
	public Map<String,String> getNetworkPermissionInfo(
			@PathParam("userid") final String userIdStr,
		    @QueryParam("networkid") String networkIdStr,
		    @QueryParam("permission") String permissionType,
			@DefaultValue("0") @QueryParam("start") int skipBlocks,
			@DefaultValue("100") @QueryParam("size") int blockSize)
			throws IllegalArgumentException, ObjectNotFoundException, NdexException, SQLException {

		logger.info("[start: Getting membership of account {} on {}]", getLoggedInUser().getUserName(), networkIdStr);
		UUID userId = UUID.fromString(userIdStr);
		if ( !userId.equals(getLoggedInUserId()))
			throw new NdexException("Checking other user's network permission is not allowed.");
		
		if ( networkIdStr != null) {
			UUID networkId = UUID.fromString(networkIdStr);
			
			Map<String,String> result = new TreeMap<>();
			try (UserDAO dao = new UserDAO ()){
				Permissions m = dao.getLoggedInUserPermissionOnNetwork(userId, networkId);
				if ( m!=null)
					result.put(networkId.toString(), m.name());			
				return result;
			} 
		}
		
		boolean inclusive = true;
		Permissions permission = Permissions.READ;
		if ( permissionType !=null )
			permission = Permissions.valueOf(permissionType);
		
		try (UserDAO dao = new UserDAO ()) {
			Map<String,String> members= dao.getUserNetworkPermissionMap(userId, permission, skipBlocks, blockSize, inclusive);
			return members;
		} 	
	}
	
/*
 * requests and responses
 * 
 */
	
	   @POST
	   @Path("/{userid}/membershiprequest")
	   @Deprecated
	   @Operation(summary = "Create Membership Request (REMOVED)", description = GROUPS_REMOVED_DESC, deprecated = true)
	   @Produces("text/plain")
	    public Response createMembershipRequest(
	    		@PathParam("userid") final String userIdStr,
	    		final MembershipRequest newRequest) {
			throw notImplemented("The NDEx group feature has been removed.");

	    }
	   
	   
	   

	   @POST
	   @Path("/{userid}/permissionrequest")
	   @Operation(summary = "Create User Permission Request", description = "Creates a request to ask the owner of the network for permission for access by the authenticated user.")
	   @Produces("text/plain")
	    public Response createPermissionRequest(
	    		@PathParam("userid") final String userIdStr,
	    		final PermissionRequest newRequest) 
	    		throws IllegalArgumentException, DuplicateObjectException, NdexException, SQLException, JsonParseException, JsonMappingException, IOException {

			if ( newRequest.getNetworkid() == null)
					throw new NdexException("Networkid is required in the Posted object.");
			if ( newRequest.getPermission() == null)
				throw new NdexException("permission is required in the Posted object.");

			
			logger.info("[start: Creating request for {}]", newRequest.getNetworkid());
			UUID userId = UUID.fromString(userIdStr);
			
			if ( !userId.equals(getLoggedInUserId()))
				throw new NdexException ("Creating request for other users are not allowed.");
			
			try (RequestDAO dao = new RequestDAO ()){	
				
				Request r = new Request(RequestType.UserNetworkAccess, newRequest);
				r.setSourceUUID(userId);
				Request request = dao.createRequest(r, this.getLoggedInUser());
				dao.commit();
				URI l = new URI (Configuration.getInstance().getHostURI()  + 
			            Configuration.getInstance().getRestAPIPrefix()+"/user/"+ userId.toString() + "/permissionrequest/"+
						request.getExternalId());

				return Response.created(l).entity(l).build();
			} catch (URISyntaxException e) {
				throw new NdexException ("Failed to create location URL: " + e.getMessage(), e);
			} finally {
				logger.info("[end: Request created]");
			}
	    	
	    }
	   
	   
	   	@GET
		@Path("/{userid}/permissionrequest/{requestid}")
		@Operation(summary = "Get a User's Permission Requests by id", description = "Returns the permission request object specified by requestid.")
		@Produces("application/json")
		public Request getPermissionRequestById(@PathParam("userid") String userIdStr,
				@PathParam("requestid") String requestIdStr) throws NdexException, SQLException, JsonParseException, JsonMappingException, IllegalArgumentException, IOException {

			logger.info("[start: Getting requests sent by user {}]", getLoggedInUser().getUserName());
			
			UUID userId = UUID.fromString(userIdStr);
			UUID requestId = UUID.fromString(requestIdStr);
			
			if ( !userId.equals(getLoggedInUserId()))
				throw new UnauthorizedOperationException("Accessing other user's requests is not allowed.");
			
			
			try (RequestDAO dao = new RequestDAO ()){
				Request reqs= dao.getRequest(requestId, getLoggedInUser());
				logger.info("[end: Returning request]");
				return reqs;
			}
		}
		
	
	   	@GET
		@Path("/{userid}/permissionrequest")
		@Operation(summary = "Get a User's Permission Requests", description = "Returns a JSON array of permission request objects in which the authenticated user is either the recipient or the sender.")
		@Produces("application/json")
		public List<Request> getPermissionRequests (
				 @PathParam("userid") String userIdStr,
				  @QueryParam("type") String queryType
				) throws NdexException, SQLException, JsonParseException, JsonMappingException, IOException {

			String qT = null;
			if ( queryType !=null) {
				qT = queryType.toLowerCase();
				if ( !qT.equals("sent") && !qT.equals("received"))
					throw new NdexException ("Type parameter of this function can only be 'sent' or 'received'.");
			}
			
			UUID userId = UUID.fromString(userIdStr);
			if ( !userId.equals(getLoggedInUserId()))
				throw new UnauthorizedOperationException("Accessing other user's requests is not allowed.");
			
			try (RequestDAO dao = new RequestDAO ()){
				if (qT == null) {
					List<Request> reqs= dao.getSentRequestByUserId(this.getLoggedInUserId(), RequestType.AllNetworkAccess,0, -1);
					List<Request> reqs2= dao.getPendingNetworkAccessRequestByUserId(this.getLoggedInUserId(),0, -1);
					 reqs.addAll(reqs2);
					 return reqs;

				}
				
				List<Request> reqs;
				if ( qT.equals("sent")) {
					 reqs= dao.getSentRequestByUserId(this.getLoggedInUserId(),RequestType.AllNetworkAccess,0, -1);
				} else {
					reqs= dao.getPendingNetworkAccessRequestByUserId(this.getLoggedInUserId(),0, -1);
				}
				
				return reqs;

			}
		}   
	   	

	   	@GET
		@Deprecated
		@Path("/{userid}/membershiprequest")
		@Operation(summary = "Get a User's Membership Requests (REMOVED)", description = GROUPS_REMOVED_DESC, deprecated = true)
		@Produces("application/json")
		public List<Request> getMembershipRequests (
				 @PathParam("userid") String userIdStr,
				  @QueryParam("type") String queryType
				) {
			throw notImplemented("The NDEx group feature has been removed.");
		}
	   	
	   	
	   	@GET
			@Path("/{userid}/membershiprequest/{requestid}")
		@Deprecated
		@Operation(summary = "Get a User's Membership Request by id (REMOVED)", description = GROUPS_REMOVED_DESC, deprecated = true)
			@Produces("application/json")
			public Request getMembershipRequestById(
					 @PathParam("userid") String userIdStr,
					 @PathParam("requestid") String requestIdStr
					) {
				throw notImplemented("The NDEx group feature has been removed.");
			}
	   	
	   	@PUT
		@Path("/{userid}/membershiprequest/{requestid}")
		@Deprecated
		@Operation(summary = "Respond to Membership Request (REMOVED)", description = GROUPS_REMOVED_DESC, deprecated = true)
		@Produces("application/json")
		public void respondMembershipRequest(
				 @PathParam("userid") String userIdStr,
				 @PathParam("requestid") String requestIdStr,
				 @QueryParam("action")  String action,
				 @QueryParam("message") String message
				) {
			throw notImplemented("The NDEx group feature has been removed.");
		}
	   	
	   	
	   	@PUT
		@Path("/{userid}/permissionrequest/{requestid}")
		@Operation(summary = "Respond to Permission Request", description = "Respond to a permission request with accept or deny action. The user must be the network owner to respond to permission requests.")
		@Produces("application/json")
		public void respondPermissionRequest(
				 @PathParam("userid") String userIdStr,
				 @PathParam("requestid") String requestIdStr,
				 @QueryParam("action")  String action,
				 @QueryParam("message") String message
				) throws NdexException, SQLException, IOException {

			logger.info("[start: Getting requests sent by user {}]", getLoggedInUser().getUserName());
			
			UUID userId = UUID.fromString(userIdStr);
			if ( !userId.equals(getLoggedInUserId()))
				throw new UnauthorizedOperationException("Accessing other user's requests is not allowed.");
			
			UUID requestId = UUID.fromString(requestIdStr);
			
			if ( action == null)
				throw new NdexException("Action parameter is required.");
			String act = action.toLowerCase();
			if ( !act.equals("accept") && !act.equals("deny"))
				throw new NdexException("Value of action parameter can only be 'accept' or 'deny'.");
			
			Request reqs;
			try (RequestDAO dao = new RequestDAO ()){
				reqs= dao.getRequest(requestId, getLoggedInUser());
			}

			// check if user is the admin of network
			try ( PostgresNetworkDAO ndao = new PostgresNetworkDAO()) {
				if (!ndao.isAdmin(reqs.getDestinationUUID(), getLoggedInUserId()))
					throw new UnauthorizedOperationException("Authenticated user is not an admin of the network.");
			}

			// act on it
			reqs.setResponseMessage(message);
			if ( act.equals("accept")) {
				reqs.setResponse(ResponseType.ACCEPTED);
				try ( PostgresNetworkDAO ndao = new PostgresNetworkDAO()) {
					// No re-index: the search document holds no permission state. Who may find a network
					// is resolved per request from the database into a SearchScope, so the grant takes
					// effect on the grantee's very next search.
					ndao.grantPrivilegeToUser(reqs.getDestinationUUID(), reqs.getSourceUUID(), reqs.getPermission());
					ndao.commit();
				}
			} else {
				reqs.setResponse(ResponseType.DECLINED);
			}
				
			try (RequestDAO dao = new RequestDAO ()){
				dao.updateRequest(requestId,reqs, getLoggedInUser());	
				dao.commit();
			}
			
			
		}   
	   	
	   	
	   	@DELETE
		@Path("/{userid}/membershiprequest/{requestid}")
		@Deprecated
		@Operation(summary = "Delete Membership Request (REMOVED)", description = GROUPS_REMOVED_DESC, deprecated = true)
		@Produces("application/json")
		public void deleteMembershipRequestById(
					 @PathParam("userid") String userIdStr,
					 @PathParam("requestid") String requestIdStr
					) {
				throw notImplemented("The NDEx group feature has been removed.");
			}

	
	   	@DELETE
		@Path("/{userid}/permissionrequest/{requestid}")
		@Operation(summary = "Delete Permission Request", description = "Delete a permission request by its ID. The authenticated user must be the owner of the request.")
		@Produces("application/json")
		public void deletePermissionRequestById(
					 @PathParam("userid") String userIdStr,
					 @PathParam("requestid") String requestIdStr
					) throws NdexException, SQLException {

				UUID userId = UUID.fromString(userIdStr);
				if ( !userId.equals(getLoggedInUserId()))
					throw new UnauthorizedOperationException("Accessing other user's requests is not allowed.");
				
				UUID requestId = UUID.fromString(requestIdStr);
				
				try (RequestDAO dao = new RequestDAO()) {
					
					dao.deletePermissionRequest(requestId, this.getLoggedInUserId());
					dao.commit();
				}
			}   

	   	
	   	@GET
	   	@Path("/{userid}/showcase")
	   	@Deprecated
	   	@Operation(
	   	    summary = "[DEPRECATED] Get User's Showcase Networks",
	   	    description = "DEPRECATED: Use /v3/users/{userid}/home instead. Returns list of public networks, folders and shortcuts from a user's home folder or those shared with the viewer."
	   	)
	   	@Produces("application/json")
	   	@PermitAll
	   	public List<FileItemSummary> getUserShowcaseNetworks(
	   	        @PathParam("userid") String userIdStr
	   	) throws Exception {
	   	    
	   	    UUID userId = UUID.fromString(userIdStr);
	   	    UUID requesterId = getLoggedInUserId();
	   	    boolean compact = true;
		    boolean isSelf = requesterId != null && requesterId.equals(userId);

		    List<FileItemSummary> items;
	        if (isSelf) {
		        try (FolderDAO dao = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
		            items = dao.listRootItemsOfUser(userId, compact, null);
		        }
	        } else if (requesterId != null) {
	            // Shared-with-me content in user's home folder
	            try (NetworkDAO networkDAO = Configuration.getInstance().getDAOFactory().getNetworkDAO()) {
	                items = networkDAO.listNetworksSharedBySpecificUser(requesterId, userId, compact);
	            }
	            try (FolderDAO folderDAO = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
	            	items.addAll(folderDAO.listFoldersSharedBySpecificUser(requesterId, userId, compact));
	            	items.addAll(folderDAO.listPublicRootItemsOfUser(userId, compact, FileType.SHORTCUT));
	            }
	        } else {
	            // Anonymous - public content only
	            try (FolderDAO folderDAO = Configuration.getInstance().getDAOFactory().getFolderDAO()) {
	                items = folderDAO.listPublicRootItemsOfUser(userId, compact);
	            }
	        }

	   	    return items;
	   	}  
	   	
	  	@GET
		@Path("/{userid}/networksummary")
	  	// @Deprecated
		@Operation(summary = "[DEPRECATED] Get User's Account Page Networks",
				description = "DEPRECATED: Use /v3/users/{userid}/home instead. This is a function designed to support "
				+ "My Account pages in NDEx applications. It returns a list of NetworkSummary objects: the networks "
				+ "this user owns together with the networks shared directly with this user, most recently "
				+ "modified first. The 'userid' must be the authenticated user's.\n\n"
				+ "**Networks only.** The v2 API has no concept of folders or shortcuts, so this call never returns "
				+ "a folder or a shortcut and does not follow a shortcut to the network it points at. A network the "
				+ "user owns is listed whichever folder it is in. A network the user can reach only through a "
				+ "shortcut, or only because a folder was shared with them, is not listed; use the v3 file "
				+ "functions (/v3/users/{userid}/home, /v3/files) for those.\n\n"
				+ "**Paging.** 'offset' and 'limit' apply to the whole list. With 'limit=0' (the default) every "
				+ "network is returned and 'offset' is ignored. 'networkCount' from "
				+ "GET /v2/user/{userid}/networkcount is the length of the unpaged list, so an 'offset' equal to "
				+ "it returns an empty list.")
		@Produces("application/json")
		public List<NetworkSummary> getNetworkSummariesForMyAccountPage(
						@PathParam("userid") String userIdStr,
						@DefaultValue("0") @QueryParam("offset") int offset,
						@DefaultValue("0") @QueryParam("limit") int limit
			) throws SQLException, JsonParseException, JsonMappingException, IOException, UnauthorizedOperationException {

			UUID userId = UUID.fromString(userIdStr);
			if ( !userId.equals(getLoggedInUserId()))
				throw new UnauthorizedOperationException("Userid has to be the same as the autheticated user's");
			
			try (PostgresNetworkDAO dao = new PostgresNetworkDAO()) {
				// Networks only: the networks owned plus those shared directly, paged in SQL. v2 has no folders or shortcuts,
				// so nothing is added from the shortcut or folder tables. Anything appended here would sit outside
				// offset/limit and outside what getNumNetworksForMyAccountPage counts (issue #155).
				return dao.getNetworkSummariesForMyAccountPage(userId, offset, limit);
			} 
					
		}       	


	  	@GET
		@Path("/{userid}/networkcount")
		@Operation(summary = "Get Number of Networks in User's account page", description = "This is a convenience function designed to support My Account pages in NDEx applications. The returned object tells the number of NetworkSummary and networkSet objects for this page. 'networkCount' is the length of the unpaged list GET /v2/user/{userid}/networksummary returns: the networks this user owns plus the networks shared directly with this user. Shortcuts, and the networks they point at, are not counted. Note 'networkSetCount' counts the user's **home-root** v3 folders, since a network set id is a folder id; it always equals the unpaged length of GET /v2/user/{userid}/networksets. A folder nested inside another folder is not counted.")
		@Produces("application/json")
		public Map<String,Integer> getNumNetworksForMyAccountPage(
						 @PathParam("userid") String userIdStr
			) throws SQLException, NdexException {

			UUID userId = UUID.fromString(userIdStr);
			if ( !userId.equals(getLoggedInUserId()))
				throw new UnauthorizedOperationException("Userid has to be the same as autheticated user's");

			Map<String, Integer> result = new HashMap<>(2);
			try (PostgresNetworkDAO dao = new PostgresNetworkDAO()) {
				result.put("networkCount",  dao.getNumNetworksForMyAccountPage(userId));
			}
			// Counted with the same predicate listSetsOfUser pages over (owneruuid=? AND parent IS NULL
			// AND is_deleted=false), so this number can never disagree with the list it describes. The
			// endpoint is self-only, so the readability filtering that applies to a non-self list caller
			// is irrelevant here.
			result.put("networkSetCount", new NetworkSetFolderServiceImpl(
					Configuration.getInstance().getDAOFactory()).countSetsOfUser(userId));

			return result;
		}
	  	
	  	
	   	@GET
		@Path("/{userid}/networksets")
		@Deprecated
		@Operation(summary = "Get All Network Sets owned by a user (DEPRECATED)",
				description = FOLDER_BACKED_NETWORKSET_DESC
				+ " Lists the **folders** this user owns at the home root — the only place a network set is "
				+ "created. A folder nested inside another folder is not listed and is not counted by "
				+ "GET /v2/user/{userid}/networkcount, even if it was created here and later moved; "
				+ "GET /v2/networkset/{networksetid} still serves it directly. The 'showcase' parameter is a "
				+ "**no-op**: folders have no showcase flag, so passing showcase=true does not filter the "
				+ "result. With summary=true each set is returned without its members, as \"networks\":[] "
				+ "rather than with the field omitted. Legacy fields without a folder equivalent are not "
				+ "returned: 'showcased' is always false, 'doi' absent, 'properties' empty. A caller other "
				+ "than the owner sees only the folders they may read.",
				deprecated = true)
		@ApiResponse(responseCode = "200", description = "The network sets owned by the user")
		@Produces("application/json")
		@PermitAll
		public  List<NetworkSet> getNetworksetsByUserId(
					 @PathParam("userid") String userIdStr,
						@DefaultValue("0") @QueryParam("offset") int offset,
						@DefaultValue("0") @QueryParam("limit") int limit,
						@DefaultValue("false") @QueryParam("summary") boolean summaryOnly,
						@DefaultValue("false") @QueryParam("showcase") boolean showcasedOnly
					) throws Exception {
			UUID ownerId = UUID.fromString(userIdStr);
			// showcasedOnly is accepted and ignored: there is no folder equivalent of the legacy
			// network_set.showcased column. Documented as a no-op above rather than silently filtering
			// everything out, which is what treating it as a real filter would do.
			return new NetworkSetFolderServiceImpl(Configuration.getInstance().getDAOFactory())
					.listSetsOfUser(ownerId, getLoggedInUserId(), offset, limit, summaryOnly);
	}

	/**************************************************************************
	 * Authenticates a user from Google OAuth openID Connect
	 * 
	 * @return JWT object to the client

	 **************************************************************************/
/*	@GET
	@PermitAll
	@NdexOpenFunction
	@Path("/google/authenticate")
	@Produces("application/json")
	@ApiDoc("Callback endpoint for Google OAuth OpenId Connect.")
	public String authenticateFromGoogle()
			throws NdexException, ClientProtocolException, IOException, IllegalArgumentException, NoSuchAlgorithmException, SQLException {
		
		logger.info("[start: Authenticate user using Google oauth endpoint]");

		GoogleOpenIDAuthenticator authenticator = BasicAuthenticationFilter.getGoogleOAuthAuthenticatior();
		if ( authenticator ==null ) {
			logger.error("[end: Unauthorized user from google. Server is not configure to support this.]");
			throw new UnauthorizedOperationException("Server is not configured to Support Google OAuth.");
		}
		
		String qStr = this._httpRequest.getQueryString();
   	    System.out.println(qStr);

 	    String theString =authenticator.getIDTokenFromQueryStr(qStr);
		return theString;
	} */
	
/*	
	@POST
	@PermitAll
	@NdexOpenFunction
	@Path("/google/authenticate/renew")
	@Produces("application/json")
	@ApiDoc("renew the given accessToken on Ndex server.")
	public String renewGoogleToken(OAuthTokenRenewRequest renewRequest)
			throws NdexException, ClientProtocolException, IOException {
		
		logger.info("[start: renew Google access token by refresh token]");

		GoogleOpenIDAuthenticator authenticator = BasicAuthenticationFilter.getGoogleOAuthAuthenticatior();
		if ( authenticator ==null ) {
			logger.error("[end: Unauthorized user from google. Server is not configure to support this.]");
			throw new UnauthorizedOperationException("Server is not configured to Support Google OAuth.");
		}
		
		//String qStr = this._httpRequest.getQueryString();
  
 	    String theString =authenticator.getNewAccessTokenByRefreshToken(
 	    		renewRequest.getAccessToken(), renewRequest.getRefreshToken());
 	    
		return theString;
	}
		

	@GET
	@PermitAll
	@NdexOpenFunction
	@Path("/google/authenticate/revoke/{accessToken}")
	@Produces("application/json")
	@ApiDoc("Callback endpoint for Google OAuth OpenId Connect.")
	public void revokeGoogleAccessToken(@PathParam("accessToken") String accessToken)
			throws NdexException, ClientProtocolException, IOException {
		
		GoogleOpenIDAuthenticator authenticator = BasicAuthenticationFilter.getGoogleOAuthAuthenticatior();
		if ( authenticator ==null ) {
			logger.error("[end: Unauthorized user from google. Server is not configure to support this.]");
			throw new UnauthorizedOperationException("Server is not configured to Support Google OAuth.");
		}

		authenticator.revokeAccessToken(accessToken);
 	    
	}
	
*/

}
