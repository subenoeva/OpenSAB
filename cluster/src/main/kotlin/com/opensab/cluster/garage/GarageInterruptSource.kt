package com.opensab.cluster.garage

import com.opensab.cluster.InterruptSource
import com.opensab.cluster.PageProvider
import com.opensab.cluster.text.ClusterTextResolver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Claims the cluster interrupt stack whenever [GaragePromptController] has an active proximity
 * prompt. Re-emits the same [PageProvider] instance when prompt status moves (e.g. WAITING ->
 * SENDING -> SUCCEEDED) so the engine redraws in place rather than stacking a duplicate page.
 */
class GarageInterruptSource(
    private val controller: GaragePromptController,
    copy: ClusterTextResolver,
    pageFactory: () -> PageProvider = { GaragePromptPageProvider(controller, copy) },
) : InterruptSource {

    private val page: PageProvider by lazy(pageFactory)

    override val interrupting: Flow<PageProvider?> = controller.activePrompt.map { prompt ->
        if (prompt != null) page else null
    }
}
