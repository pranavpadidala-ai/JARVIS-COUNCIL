using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Button = System.Windows.Controls.Button;
using HorizontalAlignment = System.Windows.HorizontalAlignment;
using Orientation = System.Windows.Controls.Orientation;
using TextBox = System.Windows.Controls.TextBox;

namespace Council.Desktop.Chat;

/// <summary>Minimal dark single-line input dialog (used for renaming chats).</summary>
public static class TextPromptDialog
{
    public static string? Ask(Window owner, string title, string label, string initialValue)
    {
        var input = new TextBox
        {
            Text = initialValue,
            FontSize = 14,
            Padding = new Thickness(10, 8, 10, 8),
            Background = (System.Windows.Media.Brush)owner.FindResource("AppBackgroundBrush"),
            Foreground = (System.Windows.Media.Brush)owner.FindResource("TextPrimaryBrush"),
            CaretBrush = (System.Windows.Media.Brush)owner.FindResource("TextPrimaryBrush"),
            BorderBrush = (System.Windows.Media.Brush)owner.FindResource("BorderStrongBrush"),
            BorderThickness = new Thickness(1)
        };

        var window = new Window
        {
            Title = title,
            Owner = owner,
            Width = 420,
            SizeToContent = SizeToContent.Height,
            ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            ShowInTaskbar = false,
            Background = (System.Windows.Media.Brush)owner.FindResource("SurfaceBrush")
        };

        var ok = new Button { Content = "Save", IsDefault = true, Style = (Style)owner.FindResource("GhostButton"), Padding = new Thickness(16, 8, 16, 8), Margin = new Thickness(8, 0, 0, 0) };
        var cancel = new Button { Content = "Cancel", IsCancel = true, Style = (Style)owner.FindResource("GhostButton"), Padding = new Thickness(16, 8, 16, 8) };
        ok.Click += (_, _) => window.DialogResult = true;

        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 16, 0, 0) };
        buttons.Children.Add(cancel);
        buttons.Children.Add(ok);

        var panel = new StackPanel { Margin = new Thickness(20) };
        panel.Children.Add(new TextBlock
        {
            Text = label,
            FontSize = 13,
            Margin = new Thickness(0, 0, 0, 8),
            Foreground = (System.Windows.Media.Brush)owner.FindResource("TextSecondaryBrush")
        });
        panel.Children.Add(input);
        panel.Children.Add(buttons);
        window.Content = panel;
        window.Loaded += (_, _) =>
        {
            input.Focus();
            input.SelectAll();
            Keyboard.Focus(input);
        };

        return window.ShowDialog() == true ? input.Text : null;
    }
}
