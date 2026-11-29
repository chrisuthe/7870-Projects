package com.chrisuthe.carsurvey.ui

import android.Manifest
import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.flow.Flow
import com.chrisuthe.carsurvey.flow.Words

internal class LoadingScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page("Car Survey", listOf(Para("One moment...")))
}

internal class UnsupportedScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Not a head unit",
        listOf(
            Para("This app works only on a car head unit of the kind it was made for (FYT/SYU). This is not one."),
            Para("Nothing was recorded."),
        ),
    )
}

internal class WelcomeScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Welcome to Car Survey",
        listOf(
            Para("This app records what your car tells your head unit. With that, others can find out what can be made to work in your car."),
            Para("It asks you to press buttons in the car, one at a time, and to answer short questions. You can skip any of them, stop at any time and go on later."),
            Para("It changes no setting. It presses a real button in the car only if you ask it to, and only in cars it knows."),
            Para("Nothing is sent anywhere. It makes a file, and you decide whether to share it."),
            Para("It takes about 45 minutes. Stay parked. (There is one optional drive, for a passenger to record.)", Style.STRONG),
        ),
        primary = listOf(primary("CONTINUE") { flow.welcomed() }),
    )
}

internal class NotificationsScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Show a notification?",
        listOf(
            Para("While it records, the app can show a notification, so that you see it is recording and can come back to it with one tap."),
            Para("You can say no. Everything else works without it."),
        ),
        primary = listOf(
            primary("ALLOW") { host.ask(arrayOf("android.permission.POST_NOTIFICATIONS")) },
            btn("NOT NOW") { flow.permissionAnswered() },
        ),
    )
}

internal class LocationScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Use the speed from GPS?",
        listOf(
            Para("The app uses location only for how fast you are going: to compare it with the speed your car reports, and to press no button while you are moving."),
            Para("Where you are is never recorded."),
            Para("You can say no. Everything else works without it."),
        ),
        primary = listOf(
            primary("ALLOW") {
                host.ask(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            },
            btn("NOT NOW") { flow.permissionAnswered() },
        ),
    )
}

internal class CarScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Which car is it?",
        listOfNotNull(
            Para(Words.CAR_LOST, Style.WARN).takeIf { flow.carDamaged },
            Para("Choose yours if it is listed. Otherwise choose ANOTHER CAR: everything can be recorded there too, only the tests that press buttons are left out."),
        ),
        primary = Profiles.ALL.map { p -> primary(p.name) { flow.chooseCar(p.key) } } +
            btn("ANOTHER CAR") { flow.chooseCar(Flow.OTHER_CAR) },
    )
}

internal class DetailsScreen(host: MainActivity) : PageScreen(host) {
    private val labels = mapOf("car" to "Car", "year" to "Year", "trim" to "Trim or engine", "unit" to "Head unit model")

    override fun page() = Page(
        "About your car",
        listOf(Para("If you like. " + Words.NO_NAMES)),
        fields = Flow.DETAILS.map { Field("details.$it", labels.getValue(it)) },
        primary = listOf(primary("SAVE") { flow.saveDetails() }, btn("SKIP") { flow.skipDetails() }),
    )
}
