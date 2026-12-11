package net.badgersmc.giveaway.infrastructure.di

import net.badgersmc.giveaway.application.CancelGiveaway
import net.badgersmc.giveaway.application.DrawWinners
import net.badgersmc.giveaway.application.EnterGiveaway
import net.badgersmc.giveaway.application.ListActiveGiveaways
import net.badgersmc.giveaway.application.ResumeGiveawaysOnStartup
import net.badgersmc.giveaway.application.ScheduleGiveaway
import net.badgersmc.giveaway.application.StartGiveawayFromTemplate
import net.badgersmc.giveaway.domain.SeededRandomDraw
import net.badgersmc.giveaway.domain.ports.CelebrationBroadcaster
import net.badgersmc.giveaway.domain.ports.PlaceholderExpander
import net.badgersmc.giveaway.infrastructure.bukkit.BukkitClock
import net.badgersmc.giveaway.infrastructure.bukkit.BukkitCommandExecutor
import net.badgersmc.giveaway.infrastructure.bukkit.BukkitNameLookup
import net.badgersmc.giveaway.infrastructure.bukkit.BukkitDrawTask
import net.badgersmc.giveaway.infrastructure.bukkit.NoOpCelebrationBroadcaster
import net.badgersmc.giveaway.infrastructure.bukkit.NoOpPlaceholderExpander
import net.badgersmc.giveaway.infrastructure.bukkit.PluginLoggerAdapter
import net.badgersmc.giveaway.infrastructure.celebrate.BukkitCelebrationBroadcaster
import net.badgersmc.giveaway.infrastructure.bukkit.GiveawayCommand
import net.badgersmc.giveaway.infrastructure.bukkit.GiveawayRecoveryCommand
import net.badgersmc.giveaway.infrastructure.config.TemplateLoader
import net.badgersmc.giveaway.infrastructure.menus.AdminGiveawayMenu
import net.badgersmc.giveaway.infrastructure.menus.ChatPromptListener
import net.badgersmc.giveaway.infrastructure.menus.PlayerGiveawayMenu
import net.badgersmc.giveaway.infrastructure.menus.ScheduleWizard
import net.badgersmc.giveaway.infrastructure.papi.PlaceholderApiExpander
import net.badgersmc.giveaway.infrastructure.persistence.ExposedEntryRepository
import net.badgersmc.giveaway.infrastructure.persistence.ExposedGiveawayRepository
import net.badgersmc.giveaway.infrastructure.persistence.ExposedDrawJournal
import net.badgersmc.giveaway.infrastructure.schedule.BukkitTickScheduler
import net.badgersmc.nexus.scheduler.NexusScheduler
import org.bukkit.plugin.java.JavaPlugin

/**
 * Manual DI wiring. Domain + application are SPEAR-pure (no Nexus imports
 * allowed per implementation.md forbidden list), so use cases are
 * constructor-injected here in infrastructure rather than discovered by a
 * Nexus `@Service` scan.
 *
 * If a future need arises for reflective service discovery on
 * infrastructure-only types (menus, commands, listeners), wire `NexusContext`
 * alongside this module and pass these instances as `externalBeans`.
 */
class ServiceModule(private val plugin: JavaPlugin) {

    // Domain ports → infra adapters
    val clock = BukkitClock()
    val nameLookup = BukkitNameLookup()
    val commands = BukkitCommandExecutor()
    val logger = PluginLoggerAdapter(plugin.logger)
    val placeholders: PlaceholderExpander = PlaceholderApiExpander()
    val celebration: CelebrationBroadcaster = BukkitCelebrationBroadcaster(plugin)
    val journal = ExposedDrawJournal()
    val giveaways = ExposedGiveawayRepository()
    val entries = ExposedEntryRepository()
    val draw = SeededRandomDraw(System.nanoTime())

    // Application use cases
    val enterGiveaway = EnterGiveaway(giveaways, entries, clock)
    val listActive = ListActiveGiveaways(giveaways, entries, clock)
    val drawWinners = DrawWinners(
        journal, draw, nameLookup, placeholders, commands, celebration, logger, clock, BukkitDrawTask(plugin),
    )
    val scheduleGiveaway = ScheduleGiveaway(giveaways, clock, celebration)
    val cancelGiveaway = CancelGiveaway(giveaways, celebration)
    val templates = TemplateLoader.load(plugin.dataFolder, plugin.javaClass.classLoader)
    val startFromTemplate = StartGiveawayFromTemplate(templates, scheduleGiveaway)
    val resumeGiveawaysOnStartup = ResumeGiveawaysOnStartup(
        giveaways, { drawWinners.invoke(it) }, drawWinners::resume, clock, logger,
    )

    // Bukkit-facing
    val chatPrompt = ChatPromptListener(plugin)
    val playerMenu = PlayerGiveawayMenu(listActive, enterGiveaway)
    val scheduleWizard = ScheduleWizard(scheduleGiveaway)
    val adminMenu = AdminGiveawayMenu(giveaways, cancelGiveaway, scheduleWizard, templates, startFromTemplate)
    val giveawayCommand = GiveawayCommand(playerMenu, adminMenu, startFromTemplate, GiveawayRecoveryCommand(journal, drawWinners, clock, logger))

    val nexusScheduler = NexusScheduler(plugin)
    val scheduler = BukkitTickScheduler(
        scheduler = nexusScheduler,
        giveaways = giveaways,
        drawWinners = drawWinners,
        clock = clock,
        logger = logger,
        pollIntervalSeconds = plugin.config.getLong("scheduler.poll-interval-seconds", 1L),
    )
}

