using System.Windows;

namespace Council.Desktop;

public partial class App : System.Windows.Application
{
    /// <summary>The main ChatGPT/Claude-style chat window.</summary>
    public ShellWindow? Shell { get; private set; }

    /// <summary>The telemetry dashboard. It also owns the tray icon and the optional wake-word listener.</summary>
    public MainWindow? CommandCenter { get; private set; }

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        // The Command Center stays hidden in the tray; the chat window is the main experience.
        CommandCenter = new MainWindow();
        Shell = new ShellWindow();
        MainWindow = Shell;
        Shell.Show();

        if (e.Args.Any(arg => string.Equals(arg, "--command-center", StringComparison.OrdinalIgnoreCase)))
            CommandCenter.RestoreFromTray();
    }

    /// <summary>Opens (or focuses) the chat window, optionally pre-filling the composer.</summary>
    public static void OpenChat(string? prompt = null, bool startNewChat = false)
    {
        if (Current is App { Shell: { } shell })
            shell.OpenWithPrompt(prompt, startNewChat);
    }
}
