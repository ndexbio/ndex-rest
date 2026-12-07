package org.ndexbio.common.models.dao;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.FileType;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.NdexShortcut;
import org.ndexbio.model.object.network.VisibilityType;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;

public interface ShortcutDAO extends AutoCloseable {
	
	void commit() throws SQLException;
	
	NdexObjectUpdateStatus createShortcut(final UUID shortcutUUID, final UUID ownerId, final UUID parentUUID, final String name, final UUID targetUUID, final FileType targetType) throws SQLException;

	/**
	 * As {@code NetworkDAO.lockFolderIfWritable}: establishes in this DAO's transaction that
	 * {@code userId} may write into the live folder {@code folderId} and locks its row until the
	 * transaction ends. Call it before the first write. A null folder is the top level and is
	 * always writable.
	 */
	boolean lockFolderIfWritable(UUID folderId, UUID userId) throws SQLException;

	/**
	 * Creates a shortcut in {@code preferredParent} if, inside this DAO's transaction, that folder is
	 * still live and {@code ownerId} may still write into it; otherwise at the top level of the
	 * owner's account. A null {@code preferredParent} is the top level.
	 *
	 * <p>For a caller that has already committed the work the shortcut records, and so can no longer
	 * refuse: transferring a network leaves its old owner a shortcut where the network was, and the
	 * old owner may have lost WRITE on that folder, or the folder may have been trashed, by the time
	 * the transfer is committed. The folder's row stays locked until this transaction ends, so a delete of the folder
	 * waits for the commit and then sees the shortcut.</p>
	 */
	NdexObjectUpdateStatus createShortcutWhereWritable(final UUID shortcutUUID, final UUID ownerId, final UUID preferredParent, final String name, final UUID targetUUID, final FileType targetType) throws SQLException;
	
	boolean isReadable(UUID shortcutID, UUID userId) throws SQLException, ObjectNotFoundException;
		
	NdexShortcut getShortcut(UUID shortcutId, UUID userId) throws SQLException, ObjectNotFoundException, UnauthorizedOperationException, JsonParseException, JsonMappingException, IOException;
	
	boolean isShortcutOwner(UUID shortcutId, UUID ownerId) throws SQLException;
	
	void deleteShortcut(UUID shortcutId, boolean permanent) throws SQLException;
	
	void updateShortcut(UUID shortcutId, String name, UUID parentId) throws SQLException, JsonProcessingException, NdexException;
	
	void setShortcutVisibility(UUID shortcutId, VisibilityType visibility) throws SQLException, NdexException;
	VisibilityType getShortcutVisibility(UUID shortcutId) throws SQLException, NdexException;
	List<NdexShortcut> getShortcutsByIds(List<UUID> shortcutIds) throws SQLException;
	List<FileItemSummary> getShortcutSummariesByIds(List<UUID> shortcutIds) throws SQLException;

}
