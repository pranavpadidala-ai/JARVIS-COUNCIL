using System.Text;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media;
using WpfButton = System.Windows.Controls.Button;
using WpfClipboard = System.Windows.Clipboard;
using WpfFontFamily = System.Windows.Media.FontFamily;
using WpfHorizontalAlignment = System.Windows.HorizontalAlignment;
using WpfTextBox = System.Windows.Controls.TextBox;

namespace Council.Desktop.Chat;

/// <summary>
/// Small, dependency-free Markdown → WPF FlowDocument renderer for chat
/// replies. Supports headings, paragraphs, bold/italic, inline code, links
/// (shown as text), bullet/numbered lists, block quotes, horizontal rules and
/// fenced code blocks with a copy button. Unknown syntax is shown as text.
/// </summary>
public static partial class MarkdownRenderer
{
    private static readonly WpfFontFamily BodyFont = new("Segoe UI Variable Text, Segoe UI");
    private static readonly WpfFontFamily CodeFont = new("Cascadia Code, Cascadia Mono, Consolas");

    public static FlowDocument Render(string markdown)
    {
        var document = new FlowDocument
        {
            FontFamily = BodyFont,
            FontSize = 15,
            LineHeight = 24,
            PagePadding = new Thickness(0),
            Foreground = Brush("TextPrimaryBrush"),
            TextAlignment = TextAlignment.Left
        };

        var lines = (markdown ?? string.Empty).Replace("\r\n", "\n").Split('\n');
        var paragraph = new StringBuilder();
        List? currentList = null;
        var currentListOrdered = false;

        void FlushParagraph()
        {
            if (paragraph.Length == 0)
                return;
            var p = new Paragraph { Margin = new Thickness(0, 0, 0, 12) };
            AddInlines(p.Inlines, paragraph.ToString().Trim());
            document.Blocks.Add(p);
            paragraph.Clear();
        }

        void CloseList() => currentList = null;

        for (var i = 0; i < lines.Length; i++)
        {
            var line = lines[i];
            var trimmed = line.Trim();

            // Fenced code block
            if (trimmed.StartsWith("```", StringComparison.Ordinal))
            {
                FlushParagraph();
                CloseList();
                var language = trimmed[3..].Trim();
                var code = new StringBuilder();
                i++;
                while (i < lines.Length && !lines[i].Trim().StartsWith("```", StringComparison.Ordinal))
                {
                    code.AppendLine(lines[i]);
                    i++;
                }
                document.Blocks.Add(CreateCodeBlock(code.ToString().TrimEnd('\n', '\r'), language));
                continue;
            }

            if (string.IsNullOrWhiteSpace(trimmed))
            {
                FlushParagraph();
                CloseList();
                continue;
            }

            // Headings
            var heading = HeadingRegex().Match(trimmed);
            if (heading.Success)
            {
                FlushParagraph();
                CloseList();
                var level = heading.Groups[1].Value.Length;
                var p = new Paragraph
                {
                    FontWeight = FontWeights.SemiBold,
                    FontSize = level switch { 1 => 22, 2 => 19, 3 => 17, _ => 15.5 },
                    Margin = new Thickness(0, level <= 2 ? 10 : 6, 0, 8)
                };
                AddInlines(p.Inlines, heading.Groups[2].Value);
                document.Blocks.Add(p);
                continue;
            }

            // Horizontal rule
            if (trimmed is "---" or "***" or "___")
            {
                FlushParagraph();
                CloseList();
                document.Blocks.Add(new BlockUIContainer(new Border
                {
                    Height = 1,
                    Background = Brush("BorderSubtleBrush"),
                    Margin = new Thickness(0, 8, 0, 16)
                }));
                continue;
            }

            // Block quote
            if (trimmed.StartsWith('>'))
            {
                FlushParagraph();
                CloseList();
                var quote = new Paragraph
                {
                    Margin = new Thickness(0, 0, 0, 12),
                    Padding = new Thickness(14, 2, 0, 2),
                    BorderBrush = Brush("BorderStrongBrush"),
                    BorderThickness = new Thickness(3, 0, 0, 0),
                    Foreground = Brush("TextSecondaryBrush")
                };
                AddInlines(quote.Inlines, trimmed.TrimStart('>').Trim());
                document.Blocks.Add(quote);
                continue;
            }

            // Lists
            var bullet = BulletRegex().Match(line);
            var numbered = NumberedRegex().Match(line);
            if (bullet.Success || numbered.Success)
            {
                FlushParagraph();
                var ordered = numbered.Success;
                var indent = (ordered ? numbered.Groups[1].Value : bullet.Groups[1].Value).Replace("\t", "    ").Length;
                var text = ordered ? numbered.Groups[3].Value : bullet.Groups[2].Value;

                if (currentList is null || currentListOrdered != ordered)
                {
                    currentList = new List
                    {
                        MarkerStyle = ordered ? TextMarkerStyle.Decimal : TextMarkerStyle.Disc,
                        Margin = new Thickness(0, 0, 0, 12),
                        Padding = new Thickness(22, 0, 0, 0)
                    };
                    if (ordered && int.TryParse(numbered.Groups[2].Value, out var start) && start > 1)
                        currentList.StartIndex = start;
                    currentListOrdered = ordered;
                    document.Blocks.Add(currentList);
                }

                var item = new Paragraph { Margin = new Thickness(indent >= 2 ? 18 : 0, 0, 0, 4) };
                if (indent >= 2)
                    item.Inlines.Add(new Run("◦  ") { Foreground = Brush("TextSecondaryBrush") });
                AddInlines(item.Inlines, text);
                currentList.ListItems.Add(new ListItem(item));
                continue;
            }

            CloseList();
            if (paragraph.Length > 0)
                paragraph.Append('\n');
            paragraph.Append(line.TrimEnd());
        }

        FlushParagraph();
        if (document.Blocks.LastBlock is Paragraph last)
            last.Margin = new Thickness(last.Margin.Left, last.Margin.Top, last.Margin.Right, 0);
        return document;
    }

    private static void AddInlines(InlineCollection inlines, string text)
    {
        var position = 0;
        foreach (Match match in InlineRegex().Matches(text))
        {
            if (match.Index > position)
                AddPlain(inlines, text[position..match.Index]);

            if (match.Groups["code"].Success)
            {
                inlines.Add(new Run(match.Groups["code"].Value)
                {
                    FontFamily = CodeFont,
                    FontSize = 13.5,
                    Background = Brush("InlineCodeBrush"),
                    Foreground = Brush("InlineCodeTextBrush")
                });
            }
            else if (match.Groups["bold"].Success)
            {
                var bold = new Bold();
                AddInlines(bold.Inlines, match.Groups["bold"].Value);
                inlines.Add(bold);
            }
            else if (match.Groups["italic"].Success)
            {
                var italic = new Italic();
                AddInlines(italic.Inlines, match.Groups["italic"].Value);
                inlines.Add(italic);
            }
            else if (match.Groups["linktext"].Success)
            {
                var url = match.Groups["url"].Value;
                if (Uri.TryCreate(url, UriKind.Absolute, out var uri) &&
                    (uri.Scheme == Uri.UriSchemeHttps || uri.Scheme == Uri.UriSchemeHttp))
                {
                    var link = new Hyperlink(new Run(match.Groups["linktext"].Value))
                    {
                        NavigateUri = uri,
                        Foreground = Brush("AccentBrush"),
                        ToolTip = uri.ToString()
                    };
                    link.RequestNavigate += (_, e) =>
                    {
                        try
                        {
                            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(e.Uri.AbsoluteUri) { UseShellExecute = true });
                        }
                        catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException)
                        {
                            // Browser unavailable; the URL remains visible in the tooltip.
                        }
                        e.Handled = true;
                    };
                    inlines.Add(link);
                }
                else
                {
                    AddPlain(inlines, match.Value);
                }
            }

            position = match.Index + match.Length;
        }

        if (position < text.Length)
            AddPlain(inlines, text[position..]);
    }

    private static void AddPlain(InlineCollection inlines, string text)
    {
        var parts = text.Split('\n');
        for (var i = 0; i < parts.Length; i++)
        {
            if (i > 0)
                inlines.Add(new LineBreak());
            if (parts[i].Length > 0)
                inlines.Add(new Run(parts[i]));
        }
    }

    private static Block CreateCodeBlock(string code, string language)
    {
        var header = new DockPanel { Margin = new Thickness(14, 6, 6, 6) };
        var copy = new WpfButton
        {
            Content = "⧉  Copy code",
            Style = (Style)System.Windows.Application.Current.FindResource("GhostSmallButton"),
            HorizontalAlignment = WpfHorizontalAlignment.Right
        };
        copy.Click += async (_, _) =>
        {
            try
            {
                WpfClipboard.SetText(code);
                copy.Content = "✓  Copied";
                await Task.Delay(1500);
                copy.Content = "⧉  Copy code";
            }
            catch (System.Runtime.InteropServices.ExternalException)
            {
                copy.Content = "Clipboard busy";
            }
        };
        DockPanel.SetDock(copy, Dock.Right);
        header.Children.Add(copy);
        header.Children.Add(new TextBlock
        {
            Text = string.IsNullOrWhiteSpace(language) ? "code" : language,
            Foreground = Brush("TextSecondaryBrush"),
            FontSize = 12,
            VerticalAlignment = VerticalAlignment.Center
        });

        var body = new WpfTextBox
        {
            Text = code,
            IsReadOnly = true,
            BorderThickness = new Thickness(0),
            Background = System.Windows.Media.Brushes.Transparent,
            Foreground = Brush("CodeTextBrush"),
            FontFamily = CodeFont,
            FontSize = 13.5,
            Padding = new Thickness(14, 12, 14, 14),
            TextWrapping = TextWrapping.NoWrap,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
            VerticalScrollBarVisibility = ScrollBarVisibility.Disabled,
            CaretBrush = System.Windows.Media.Brushes.Transparent
        };

        var stack = new StackPanel();
        stack.Children.Add(new Border { Background = Brush("CodeHeaderBrush"), Child = header, CornerRadius = new CornerRadius(10, 10, 0, 0) });
        stack.Children.Add(body);

        var container = new Border
        {
            Background = Brush("CodeBackgroundBrush"),
            BorderBrush = Brush("BorderSubtleBrush"),
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(10),
            Margin = new Thickness(0, 4, 0, 14),
            Child = stack
        };
        return new BlockUIContainer(container);
    }

    private static System.Windows.Media.Brush Brush(string key) =>
        (System.Windows.Media.Brush)System.Windows.Application.Current.FindResource(key);

    [GeneratedRegex(@"^(#{1,6})\s+(.+)$")]
    private static partial Regex HeadingRegex();

    [GeneratedRegex(@"^(\s*)[-*+]\s+(.+)$")]
    private static partial Regex BulletRegex();

    [GeneratedRegex(@"^(\s*)(\d+)[.)]\s+(.+)$")]
    private static partial Regex NumberedRegex();

    [GeneratedRegex(@"`(?<code>[^`]+)`|\*\*(?<bold>.+?)\*\*|__(?<bold>.+?)__|(?<![\w*])\*(?<italic>[^*\s][^*]*?)\*(?![\w*])|\[(?<linktext>[^\]]+)\]\((?<url>[^)\s]+)\)")]
    private static partial Regex InlineRegex();
}
