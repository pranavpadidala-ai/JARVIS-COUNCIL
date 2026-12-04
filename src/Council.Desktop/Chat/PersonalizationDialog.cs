using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Council.App.Chat;
using Brush = System.Windows.Media.Brush;
using Button = System.Windows.Controls.Button;
using HorizontalAlignment = System.Windows.HorizontalAlignment;
using Orientation = System.Windows.Controls.Orientation;
using TextBox = System.Windows.Controls.TextBox;

namespace Council.Desktop.Chat;

/// <summary>"Customize JARVIS" dialog: custom instructions applied to every chat.</summary>
public static class PersonalizationDialog
{
    public static Personalization? Edit(Window owner, Personalization current)
    {
        Brush Res(string key) => (Brush)owner.FindResource(key);

        TextBox Field(string text, bool multiline) => new()
        {
            Text = text,
            FontSize = 14,
            Padding = new Thickness(10, 8, 10, 8),
            Background = Res("AppBackgroundBrush"),
            Foreground = Res("TextPrimaryBrush"),
            CaretBrush = Res("TextPrimaryBrush"),
            BorderBrush = Res("BorderStrongBrush"),
            BorderThickness = new Thickness(1),
            AcceptsReturn = multiline,
            TextWrapping = multiline ? TextWrapping.Wrap : TextWrapping.NoWrap,
            MinHeight = multiline ? 90 : 0,
            MaxHeight = multiline ? 160 : double.PositiveInfinity,
            VerticalScrollBarVisibility = multiline ? ScrollBarVisibility.Auto : ScrollBarVisibility.Disabled
        };

        TextBlock Label(string text, bool first = false) => new()
        {
            Text = text,
            FontSize = 13,
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, first ? 0 : 14, 0, 6),
            Foreground = Res("TextSecondaryBrush")
        };

        var name = Field(current.Name, multiline: false);
        var about = Field(current.About, multiline: true);
        var style = Field(current.Style, multiline: true);

        var window = new Window
        {
            Title = "Customize JARVIS",
            Owner = owner,
            Width = 520,
            SizeToContent = SizeToContent.Height,
            ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            ShowInTaskbar = false,
            Background = Res("SurfaceBrush")
        };

        var save = new Button { Content = "Save", IsDefault = false, Style = (Style)owner.FindResource("GhostButton"), Padding = new Thickness(16, 8, 16, 8), Margin = new Thickness(8, 0, 0, 0) };
        var cancel = new Button { Content = "Cancel", IsCancel = true, Style = (Style)owner.FindResource("GhostButton"), Padding = new Thickness(16, 8, 16, 8) };
        var clear = new Button { Content = "Clear all", Style = (Style)owner.FindResource("GhostButton"), Padding = new Thickness(16, 8, 16, 8) };
        save.Click += (_, _) => window.DialogResult = true;
        clear.Click += (_, _) =>
        {
            name.Clear();
            about.Clear();
            style.Clear();
        };

        var buttons = new DockPanel { Margin = new Thickness(0, 18, 0, 0), LastChildFill = false };
        DockPanel.SetDock(clear, Dock.Left);
        buttons.Children.Add(clear);
        var right = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        right.Children.Add(cancel);
        right.Children.Add(save);
        DockPanel.SetDock(right, Dock.Right);
        buttons.Children.Add(right);

        var panel = new StackPanel { Margin = new Thickness(22) };
        panel.Children.Add(new TextBlock
        {
            Text = "Custom instructions",
            FontSize = 18,
            FontWeight = FontWeights.SemiBold,
            Foreground = Res("TextPrimaryBrush"),
            Margin = new Thickness(0, 0, 0, 4)
        });
        panel.Children.Add(new TextBlock
        {
            Text = "Applied to every new and existing chat. Stored encrypted on this computer only.",
            FontSize = 12.5,
            TextWrapping = TextWrapping.Wrap,
            Foreground = Res("TextSecondaryBrush"),
            Margin = new Thickness(0, 0, 0, 16)
        });
        panel.Children.Add(Label("What should JARVIS call you?", first: true));
        panel.Children.Add(name);
        panel.Children.Add(Label("What should JARVIS know about you? (work, interests, location, goals)"));
        panel.Children.Add(about);
        panel.Children.Add(Label("How should JARVIS respond? (tone, length, format)"));
        panel.Children.Add(style);
        panel.Children.Add(buttons);
        window.Content = panel;
        window.Loaded += (_, _) =>
        {
            name.Focus();
            Keyboard.Focus(name);
        };

        if (window.ShowDialog() != true)
            return null;
        return new Personalization { Name = name.Text, About = about.Text, Style = style.Text };
    }
}
