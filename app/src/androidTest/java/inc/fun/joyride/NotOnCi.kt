package inc.`fun`.joyride

/**
 * A test that CI leaves out: it measures how fast something is, which a shared machine can't tell, or needs the ARM
 * library of the Tailscale node, which an x86 emulator can't run.
 */
@Target(AnnotationTarget.FUNCTION)
annotation class NotOnCi
