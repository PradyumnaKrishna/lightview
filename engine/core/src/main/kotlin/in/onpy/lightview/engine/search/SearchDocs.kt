// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.search

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase

/**
 * The FTS4 documents search matches words against, one per item: its name, folder, camera, lens,
 * description, place names (the cities it lies inside too) and album names. Writers only mark
 * the items they touch (`search_dirty`, by triggers); [refresh] writes the marked items' documents
 * whose words changed, and their index, in one batch, before a search matches words and after the
 * place pass.
 */
class SearchDocs(private val db: CatalogDatabase) {
    fun refresh() {
        val q = db.searchQueries
        // A plain read first: the write transaction would wait behind a pass's writes for nothing.
        if (!q.anyDirty().executeAsOne()) return
        db.transaction {
            for (doc in q.dirtyDocs().executeAsList()) {
                val text = doc.text?.let(::docText)
                // Most marks change none of the words: a place pass names a photo the same again.
                if (text == doc.indexed) continue
                doc.docid?.let(q::unindexDoc)
                if (text == null) {
                    q.dropDoc(doc.asset_id)
                } else {
                    q.putDoc(doc.asset_id, text)
                    q.indexDoc(doc.asset_id)
                }
            }
            q.clearDirty()
        }
    }
}
