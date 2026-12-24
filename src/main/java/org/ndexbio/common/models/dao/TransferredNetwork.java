package org.ndexbio.common.models.dao;

import org.ndexbio.model.object.network.VisibilityType;

/**
 * What {@link NetworkDAO#transferNetwork} leaves for its caller to do once the transaction is
 * committed: re-index the network and index the old owner's new shortcut. Each needs the visibility
 * of the row, which the transfer already has in hand.
 *
 * @param networkVisibility the visibility of the transferred network, which a transfer does not change
 * @param shortcutVisibility the visibility the old owner's shortcut was created with
 */
public record TransferredNetwork(VisibilityType networkVisibility, VisibilityType shortcutVisibility) {
}
