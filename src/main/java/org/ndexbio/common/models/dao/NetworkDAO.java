package org.ndexbio.common.models.dao;

import java.io.IOException;
import java.sql.SQLException;
import java.util.*;

import org.ndexbio.cx2.aspect.element.core.CxMetadata;
import org.ndexbio.cxio.metadata.MetaDataCollection;
import org.ndexbio.model.exceptions.NetworkConcurrentModificationException;
import org.ndexbio.model.exceptions.NdexException;
import org.ndexbio.model.exceptions.ObjectNotFoundException;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.model.object.ProvenanceEntity;
import org.ndexbio.model.object.FileItemSummary;
import org.ndexbio.model.object.NdexObjectUpdateStatus;
import org.ndexbio.model.object.Task;
import org.ndexbio.model.object.User;
import org.ndexbio.model.object.network.NetworkIndexLevel;
import org.ndexbio.model.object.network.NetworkSummary;
import org.ndexbio.model.object.network.NetworkSummaryFormat;
import org.ndexbio.model.object.network.NetworkSummaryV3;
import org.ndexbio.model.object.network.VisibilityType;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;

public interface NetworkDAO extends AutoCloseable {
    void commit() throws SQLException;
    
    NetworkSummary CreateCloneNetworkEntry(UUID networkUUID, UUID ownerId, String ownerUserName, long fileSize, UUID srcUUID) throws SQLException;

    NdexObjectUpdateStatus CreateEmptyNetworkEntry(UUID networkUUID, UUID ownerId, String ownerUserName, long fileSize, String networkName, String cxformat) throws SQLException;

    void setNetworkFileSize(UUID networkID, long fileSize) throws SQLException, NdexException;
    
    void setCX2FileSize(UUID networkID, long cx2FileSize) throws SQLException, NdexException;
    
    void setNetworkFileSizes(UUID networkID, long cxfileSize, long cx2FileSize) throws SQLException, NdexException;
    
    /**
     * The v2 delete. Final: the row is kept only as a tombstone, it is detached from its folder, and
     * it is not put in the trash bin, so nothing can restore it. The caller removes the files.
     */
    void deleteNetwork(UUID networkId, UUID userId) throws SQLException, NdexException;
    
    UUID getNetworkOwner(UUID networkId) throws SQLException, NdexException;
    
    String getNetworkName(UUID networkId) throws SQLException, NdexException;
    
    String getNetworkDOI(UUID networkId) throws SQLException, NdexException;
    
    int getNodeCount(UUID networkId) throws SQLException, ObjectNotFoundException;
    
    String getNetworkOwnerAcc(UUID networkId) throws SQLException, NdexException;
    
    void setFlag(UUID networkId, String fieldName, boolean value) throws SQLException;
    
    void saveNetworkEntry(NetworkSummary networkSummary, MetaDataCollection metadata, boolean setModificationTime) throws SQLException, NdexException, JsonProcessingException;
    
    void saveCX2NetworkEntry(NetworkSummary networkSummary, Map<String,CxMetadata> metadata, boolean setModificationTime) throws SQLException, NdexException, JsonProcessingException;
        
    boolean isReadable(UUID networkID, UUID userId) throws SQLException, ObjectNotFoundException;
    
    boolean isWriteable(UUID networkID, UUID userId) throws SQLException;
    
    boolean isReadOnly(UUID networkID) throws SQLException, ObjectNotFoundException;
    
    boolean hasDOI(UUID networkID) throws SQLException, ObjectNotFoundException;
    
    boolean isShowCased(UUID networkID) throws SQLException, ObjectNotFoundException;
    
    void setIndexLevel(UUID networkId, NetworkIndexLevel lvl) throws SQLException, NdexException;
    
    boolean isAdmin(UUID networkID, UUID userId) throws SQLException;
    
    void lockNetwork(UUID networkId) throws SQLException, NetworkConcurrentModificationException;
    
    boolean networkIsLocked(UUID networkUUID) throws ObjectNotFoundException, SQLException;
    
    boolean networkIsLocked(UUID networkUUID, int retry) throws ObjectNotFoundException, SQLException, InterruptedException;
    
    boolean networkIsValid(UUID networkUUID) throws ObjectNotFoundException, SQLException;
    
    int setProvenance(UUID networkId, ProvenanceEntity provenance) throws SQLException, NdexException, IOException;
    
    void updateNetworkProfile(UUID networkId, Map<String,String> newValues) throws NdexException, SQLException;
    
    void updateNetworkSummary(UUID networkId, NetworkSummary summary) throws NdexException, SQLException, JsonProcessingException;
    
    boolean hasCX2(UUID networkId) throws SQLException;
    
    void setCxMetadata(UUID networkId, List<CxMetadata> cx2metadata) throws SQLException, JsonProcessingException, NdexException;
    
    void updateMetadataColleciton(UUID networkId, MetaDataCollection metadata) throws SQLException, JsonProcessingException, NdexException;
    
    void checkPermissionOperationCondition(UUID networkId, UUID userId) throws SQLException, ObjectNotFoundException, NdexException;
    
    int grantPrivilegeToUser(UUID networkUUID, UUID userUUID, Permissions permission) throws NdexException, IOException, SQLException;

    int revokeUserPrivilege(UUID networkUUID, UUID userUUID) throws SQLException;
    
    void setErrorMessage(UUID networkId, String errorMessage);

    String getErrorMessage(UUID networkId) throws SQLException;
    
    void setWarning(UUID networkId, List<String> warnings) throws SQLException, NdexException;
    
    void setSubNetworkIds(UUID networkId, Set<Long> subNetworkIds) throws SQLException, NdexException;
    
    void setShowcaseFlag(UUID networkId, UUID userId, boolean bv) throws SQLException, UnauthorizedOperationException;
    
    String getNetworkAccessKey(UUID networkId) throws SQLException, ObjectNotFoundException;
    
    String enableNetworkAccessKey(UUID networkId) throws SQLException, ObjectNotFoundException;
    
    String requestDOI(UUID networkId, boolean isCertified) throws SQLException, NdexException;
    
    void cancelDOI(UUID networkId) throws SQLException, NdexException;
    
    void disableNetworkAccessKey(UUID networkId) throws SQLException;
    
    boolean accessKeyIsValid(UUID networkId, String accessKey) throws SQLException;
    
    void setNetworkFolder(UUID networkId, UUID parentId) throws SQLException, NdexException;

    /**
     * Establishes, inside this DAO's transaction, that {@code folderId} is still live and that
     * {@code userId} may write into it, by owning it or by WRITE granted on it or on a folder above
     * it, and locks the folder's row until the transaction ends.
     *
     * <p>Every request that puts an item into a folder calls this in the transaction that writes
     * the parent. The check the services make beforehand ({@code FolderWriteGuard}) runs on another
     * connection and is an answer at one moment: the folder can be moved to the trash after it, and
     * its row is still there, so the write would succeed and leave a live item inside a deleted
     * folder. {@code FolderDAO.deleteFolder} takes a conflicting lock before it looks at what a
     * folder holds, so either the delete waits and then covers the new item, or this call waits and
     * then finds the folder gone.</p>
     *
     * <p><b>Call it before the first write of the transaction.</b> A delete locks folders first and
     * the rows of what they hold afterwards, including, through the storage triggers on
     * {@code network}, the row of each network owner. A request that writes first and locks the
     * folder second takes those locks in the opposite order, and the two can deadlock.</p>
     *
     * @param folderId the folder the item is going into, or null for the top level, which needs no
     *        check and locks nothing
     * @return false if the folder does not exist, is in the trash, or the user may not write into it
     */
    boolean lockFolderIfWritable(UUID folderId, UUID userId) throws SQLException;

    /**
     * Hands one live network that {@code currentOwnerId} owns over to {@code newOwner}, in this DAO's
     * transaction, and commits nothing (issue #236). In that one transaction it
     *
     * <ul>
     * <li>makes {@code newOwner} the owner and moves the network to the top level of their account;</li>
     * <li>removes any permission {@code newOwner} held on the network, and gives the old owner WRITE
     *     on it;</li>
     * <li>creates the old owner's shortcut to the network, with the id {@code shortcutId}, in
     *     {@code shortcutParent}.</li>
     * </ul>
     *
     * <p>A request that transfers several networks calls this once for each on the same DAO and
     * commits once after the last, so that the request applies as a whole or not at all. The
     * network's owner used to be committed on its own, by {@link #grantPrivilegeToUser}, before its
     * folder was cleared, and the shortcut was written on another connection after that; a failure
     * in between left a network transferred with no shortcut.</p>
     *
     * <p>Ownership and "not in the trash" are conditions of the update itself, as in
     * {@code FolderDAO.moveItem}, so the network cannot change hands or be trashed between a check
     * and this write.</p>
     *
     * <p>It checks nothing about {@code shortcutParent}. The caller must have called
     * {@link #lockFolderIfWritable} on it, in this transaction and before the first write, and pass
     * null for the top level of the old owner's account when that answered false.</p>
     *
     * @param newOwner the user who becomes the owner; their id and user name are written
     * @return what the caller needs to re-index the network and the shortcut after the commit, or
     *         null if nothing was changed: {@code currentOwnerId} owns no live network with that id.
     *         That is one answer for an id that is not in use, a network in the trash and a network
     *         that belongs to someone else.
     */
    TransferredNetwork transferNetwork(UUID networkId, UUID currentOwnerId, User newOwner, UUID shortcutId,
            UUID shortcutParent) throws SQLException;

    /**
     * Establishes, inside this DAO's transaction, that {@code userId} is the id of a live account,
     * and keeps that account from being deleted until the transaction ends.
     *
     * <p>A request that gives a user something calls this before its first write, and before
     * {@link #lockFolderIfWritable}. A look-up made beforehand on another connection is an answer
     * at one moment: the account can be deleted after it, and the transfer then leaves a network
     * owned by a deleted account. {@code UserDAO.deleteUserById} takes a conflicting lock on the
     * same row before it looks for networks the user owns; see {@code UserDAO.lockLiveUser}.</p>
     *
     * @return the account's user name, or null if {@code userId} is not the id of a live account
     */
    String lockLiveUser(UUID userId) throws SQLException;

    /**
     * Stores a task in this DAO's transaction and commits nothing, so that the work a request
     * queues is committed with the change it follows, or not at all (issue #236).
     *
     * <p>The caller hands the task to the in-memory queue once the transaction is committed, with
     * {@code NdexServerQueue.addSystemTaskToQueue}. {@code NdexServerQueue.addSystemTask} stores the
     * task on a connection of its own, after the change has been committed: if that insert fails,
     * the change stands and nothing is left to say that the work is owed.</p>
     */
    void storeTask(Task task) throws SQLException, NdexException, JsonProcessingException;
    
    UUID getNetworkFolder(UUID networkId) throws SQLException;

    /**
     * Resolves what a search request may reach through folder propagation. Exposed on the DAO because it
     * shares the DAO's connection, and because search runs outside any DAO that would otherwise own a
     * {@link FilePermissionResolver}.
     *
     * @see FilePermissionResolver#searchScope
     */
    SearchScope resolveSearchScope(UUID userId, Permissions atLeast) throws SQLException;
    
    /**
     * The v3 soft delete: moves the network to its owner's trash bin as a trash root, where it can be
     * restored until trash retention permanently deletes it. Files and permissions are kept, and so
     * is the modification time: when the network was trashed is recorded in {@code trashed_at}.
     */
    void deleteNetworkLogical(UUID networkId, UUID userId) throws SQLException, NdexException;
    
    /**
     * Physically removes a live network's row and the rows that reference it, bypassing the trash
     * bin. The caller removes the files.
     */
    void deleteNetworkPermanently(UUID networkId, UUID userId) throws SQLException, NdexException;
    
    List<FileItemSummary> listNetworksSharedBySpecificUser(UUID userId, UUID ownerId, boolean compact) throws SQLException;
        
    void rollback() throws SQLException;

    Map<String,String> getNetworkUserPermissions(UUID networkId, Permissions permission, int skipBlocks, int blockSize) 
			throws SQLException;

    void setDOI (UUID networkId, String DOIStr) throws SQLException, NdexException;

    NetworkSummary getNetworkSummaryById (UUID networkId) throws SQLException, ObjectNotFoundException, JsonParseException, JsonMappingException, IOException;
    
    VisibilityType getNetworkVisibility(UUID networkId) throws SQLException, NdexException;
    
    NetworkSummaryV3 getNetworkMetadataById (UUID networkId, NetworkSummaryFormat format) throws SQLException, JsonParseException, JsonMappingException, IOException, NdexException;
    
    List<CxMetadata> getCx2MetaDataList(UUID networkId) throws SQLException, IOException, NdexException;
    
    int getNetworkEdgeCount (UUID networkId) throws SQLException, ObjectNotFoundException;
    
    NdexObjectUpdateStatus clearNetworkSummary(UUID networkId, long fileSize) throws SQLException, NdexException;
    
    void unlockNetwork (UUID networkId) throws  SQLException;

    Map<Permissions, Collection<String>> getAllMembershipsOnNetwork(UUID networkId)
            throws ObjectNotFoundException, NdexException, SQLException;
    List<NetworkSummary> getNetworkSummariesByIds(List<UUID> networkIds) throws SQLException, JsonParseException, JsonMappingException, IOException;
} 