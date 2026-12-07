package org.ndexbio.rest.services.v3.files;

import static org.easymock.EasyMock.createMock;
import static org.easymock.EasyMock.expect;
import static org.easymock.EasyMock.expectLastCall;
import static org.easymock.EasyMock.replay;
import static org.easymock.EasyMock.verify;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.UUID;

import org.junit.BeforeClass;
import org.junit.Test;
import org.ndexbio.common.models.dao.DAOFactory;
import org.ndexbio.common.models.dao.FolderDAO;
import org.ndexbio.model.exceptions.UnauthorizedOperationException;
import org.ndexbio.model.object.Permissions;
import org.ndexbio.rest.Configuration;
import org.ndexbio.rest.TestConfigHelper;

/**
 * The rule every route applies before it puts an item into a folder (issue #235): the caller owns the
 * folder, or holds WRITE on it directly or through a folder above it.
 *
 * <p>The DAO mocks are strict, so each case also pins down what the guard does <em>not</em> do: a
 * request for the top level opens no DAO, and the owner is let through without a permission lookup.</p>
 */
public class TestFolderWriteGuard {

	private static final UUID FOLDER = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
	private static final UUID USER = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

	@BeforeClass
	public static void initConfiguration() throws Exception {
		TestConfigHelper.initIfNeeded();
	}

	/** A folder DAO that reports the given ownership and effective permission for {@link #FOLDER}. */
	private static FolderDAO folderDao(boolean isOwner, Permissions effective) throws Exception {
		FolderDAO dao = createMock(FolderDAO.class);
		expect(dao.isFolderOwner(FOLDER, USER)).andReturn(isOwner);
		if (!isOwner)
			expect(dao.getEffectivePermission(FOLDER, USER)).andReturn(effective);
		return dao;
	}

	@Test
	public void ownerMayWriteWithoutAPermissionLookup() throws Exception {
		FolderDAO dao = folderDao(true, null);
		replay(dao);

		FolderWriteGuard.requireWritable(dao, FOLDER, USER);

		verify(dao);
	}

	/** The effective permission already folds in grants on ancestor folders; WRITE is enough. */
	@Test
	public void effectiveWriteMayWrite() throws Exception {
		FolderDAO dao = folderDao(false, Permissions.WRITE);
		replay(dao);

		FolderWriteGuard.requireWritable(dao, FOLDER, USER);

		verify(dao);
	}

	@Test
	public void readOnlyIsRefused() throws Exception {
		FolderDAO dao = folderDao(false, Permissions.READ);
		replay(dao);

		assertThrows(UnauthorizedOperationException.class,
				() -> FolderWriteGuard.requireWritable(dao, FOLDER, USER));
		verify(dao);
	}

	/** Also what a folder that does not exist, or sits in the trash, resolves to. */
	@Test
	public void noPermissionIsRefused() throws Exception {
		FolderDAO dao = folderDao(false, null);
		replay(dao);

		assertThrows(UnauthorizedOperationException.class,
				() -> FolderWriteGuard.requireWritable(dao, FOLDER, USER));
		verify(dao);
	}

	/** Null is the top level of the caller's own account: nothing to authorize, nothing to look up. */
	@Test
	public void topLevelNeedsNoCheck() throws Exception {
		FolderDAO dao = createMock(FolderDAO.class);
		DAOFactory factory = createMock(DAOFactory.class);
		replay(dao, factory);
		Configuration.getInstance().setDAOFactory(factory);

		FolderWriteGuard.requireWritable(null, USER);
		FolderWriteGuard.requireWritable(dao, null, USER);

		verify(dao, factory);
	}

	/** The overload that opens its own DAO must close it, on refusal as well as on success. */
	@Test
	public void theDaoItOpensIsClosedWhenTheCallerIsRefused() throws Exception {
		FolderDAO dao = folderDao(false, Permissions.READ);
		dao.close();
		expectLastCall();
		DAOFactory factory = createMock(DAOFactory.class);
		expect(factory.getFolderDAO()).andReturn(dao);
		replay(dao, factory);
		Configuration.getInstance().setDAOFactory(factory);

		assertThrows(UnauthorizedOperationException.class,
				() -> FolderWriteGuard.requireWritable(FOLDER, USER));
		verify(dao, factory);
	}

	@Test
	public void theDaoItOpensIsClosedWhenTheCallerIsAllowed() throws Exception {
		FolderDAO dao = folderDao(false, Permissions.WRITE);
		dao.close();
		expectLastCall();
		DAOFactory factory = createMock(DAOFactory.class);
		expect(factory.getFolderDAO()).andReturn(dao);
		replay(dao, factory);
		Configuration.getInstance().setDAOFactory(factory);

		FolderWriteGuard.requireWritable(FOLDER, USER);

		verify(dao, factory);
	}

	// ── the same rule as a yes or no ────────────────────────────────────────────────────────────
	//
	// For a route that has somewhere else to put the item: ownership transfer leaves the old owner's
	// shortcut at their top level when they can no longer write to the folder the network was in.

	@Test
	public void isWritableAnswersInsteadOfThrowing() throws Exception {
		FolderDAO owner = folderDao(true, null);
		FolderDAO writer = folderDao(false, Permissions.WRITE);
		FolderDAO reader = folderDao(false, Permissions.READ);
		FolderDAO stranger = folderDao(false, null);
		replay(owner, writer, reader, stranger);

		assertTrue(FolderWriteGuard.isWritable(owner, FOLDER, USER));
		assertTrue(FolderWriteGuard.isWritable(writer, FOLDER, USER));
		assertFalse(FolderWriteGuard.isWritable(reader, FOLDER, USER));
		assertFalse(FolderWriteGuard.isWritable(stranger, FOLDER, USER));

		verify(owner, writer, reader, stranger);
	}

	@Test
	public void isWritableTreatsTheTopLevelAsWritableWithoutALookup() throws Exception {
		FolderDAO dao = createMock(FolderDAO.class);
		DAOFactory factory = createMock(DAOFactory.class);
		replay(dao, factory);
		Configuration.getInstance().setDAOFactory(factory);

		assertTrue(FolderWriteGuard.isWritable(null, USER));
		assertTrue(FolderWriteGuard.isWritable(dao, null, USER));

		verify(dao, factory);
	}

	@Test
	public void isWritableClosesTheDaoItOpens() throws Exception {
		FolderDAO dao = folderDao(false, Permissions.READ);
		dao.close();
		expectLastCall();
		DAOFactory factory = createMock(DAOFactory.class);
		expect(factory.getFolderDAO()).andReturn(dao);
		replay(dao, factory);
		Configuration.getInstance().setDAOFactory(factory);

		assertFalse(FolderWriteGuard.isWritable(FOLDER, USER));

		verify(dao, factory);
	}
}
