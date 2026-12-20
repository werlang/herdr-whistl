package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.chat.ChatTranscriptService

/**
 * The fake data set the debug build can run on instead of the real repositories (demo mode, phase 4).
 *
 * Main code never names a fake. It asks the `DemoCores` provider for a [DemoCore], which exists in two source sets:
 * debug returns the fake, release returns `null`. So no fake class is compiled into a release build.
 */
interface DemoCore {
    /** The machines to show. */
    val machines: MachinesRepository

    /** The agents to show. */
    val agents: AgentsRepository

    /** The spaces to show. */
    val spaces: SpacesRepository

    /** The terminals the Agent screen opens, with static demo output. */
    val terminals: TerminalRepository

    /** The installed agents of each demo machine. */
    val installed: InstalledAgentsRepository

    /** A fixed demo public key line. */
    val clientKey: ClientPublicKey

    /** The subscription limits the demo machines report, so the card's limits line has something to show (0.7.4). */
    val limits: LimitsRepository

    /** The chat conversations the demo agents show, without contacting a machine. */
    val chat: ChatTranscriptService

    /** The demo model catalogs, so demo mode exercises the two-screen control without contacting a machine. */
    val modelCatalogs: ModelCatalogRepository
}
