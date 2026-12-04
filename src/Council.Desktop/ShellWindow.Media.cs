using System.Diagnostics;
using System.IO;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Council.App.Chat;
using Council.Core.Models;
using Button = System.Windows.Controls.Button;
using Clipboard = System.Windows.Clipboard;
using Cursors = System.Windows.Input.Cursors;
using HorizontalAlignment = System.Windows.HorizontalAlignment;
using Orientation = System.Windows.Controls.Orientation;

namespace Council.Desktop;

/// <summary>Attachments (unlimited files and images) and image creation for the chat window.</summary>
public partial class ShellWindow
{
    /// <summary>Total attachment text given to the model per message; the newest files come first.</summary>
    private const int MaxAttachmentChars = 600_000;

    private readonly List<string> _draftAttachments = [];
    private readonly Dictionary<string, string> _attachmentTextCache = new(StringComparer.OrdinalIgnoreCase);
    private bool _imageMode;
    private ImageGenerationClient? _imageClient;
    private string? _imageProblem;

    private static string CreatedImagesFolder =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "JARVIS");

    private static string PastedFilesFolder =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "JARVIS", "Attachments");

    private void InitializeImageCreation()
    {
        _imageClient = ImageGenerationClient.FromEnvironment(out _imageProblem);
        ImageModeButton.ToolTip = _imageClient is null
            ? "Create image — needs GEMINI_API_KEY or OPENAI_API_KEY"
            : $"Create an image with {_imageClient.ProviderName} ({_imageClient.Model})";
    }

    // ------------------------------------------------------------------
    // Draft attachments
    // ------------------------------------------------------------------

    private void AddDraftAttachments(IEnumerable<string> paths)
    {
        var added = 0;
        foreach (var path in paths)
        {
            if (Directory.Exists(path))
            {
                // A dropped folder adds the files inside it (top level).
                AddDraftAttachments(Directory.EnumerateFiles(path));
                continue;
            }
            if (!File.Exists(path) || _draftAttachments.Contains(path, StringComparer.OrdinalIgnoreCase))
                continue;
            _draftAttachments.Add(path);
            added++;
        }
        if (added > 0)
        {
            RenderAttachmentChips();
            UpdateSendButton();
            MessageInput.Focus();
        }
    }

    private void RenderAttachmentChips()
    {
        AttachmentPanel.Children.Clear();
        foreach (var path in _draftAttachments)
        {
            var captured = path;
            AttachmentPanel.Children.Add(CreateAttachmentChip(path, () =>
            {
                _draftAttachments.Remove(captured);
                RenderAttachmentChips();
                UpdateSendButton();
            }));
        }
        AttachmentScroll.Visibility = _draftAttachments.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private FrameworkElement CreateAttachmentChip(string path, Action? onRemove)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal };
        if (AttachmentReader.IsImage(path) && File.Exists(path))
        {
            row.Children.Add(new Border
            {
                Width = 36,
                Height = 36,
                CornerRadius = new CornerRadius(8),
                Background = new ImageBrush(LoadBitmap(path, 96)) { Stretch = Stretch.UniformToFill }
            });
        }
        else
        {
            row.Children.Add(new Border
            {
                Width = 36,
                Height = 36,
                CornerRadius = new CornerRadius(8),
                Background = Res("AccentBrush"),
                Child = new TextBlock
                {
                    Text = Path.GetExtension(path).TrimStart('.').ToUpperInvariant() is { Length: > 0 and <= 4 } ext ? ext : "FILE",
                    FontSize = 10,
                    FontWeight = FontWeights.Bold,
                    Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0x0D, 0x0D, 0x0D)),
                    HorizontalAlignment = HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                }
            });
        }
        var name = new TextBlock
        {
            Text = Path.GetFileName(path),
            MaxWidth = 180,
            TextTrimming = TextTrimming.CharacterEllipsis,
            Margin = new Thickness(8, 0, 4, 0),
            FontSize = 12.5,
            Foreground = Res("TextPrimaryBrush"),
            VerticalAlignment = VerticalAlignment.Center,
            ToolTip = path
        };
        row.Children.Add(name);
        if (onRemove is not null)
        {
            var remove = new Button
            {
                Style = (Style)FindResource("IconButton"),
                Content = "",
                Width = 26,
                Height = 26,
                FontSize = 10,
                ToolTip = "Remove"
            };
            remove.Click += (_, _) => onRemove();
            row.Children.Add(remove);
        }
        else
        {
            row.Cursor = Cursors.Hand;
            row.MouseLeftButtonUp += (_, _) => OpenWithShell(path);
        }
        return new Border
        {
            Background = Res("AppBackgroundBrush"),
            BorderBrush = Res("BorderSubtleBrush"),
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(4, 4, 6, 4),
            Margin = new Thickness(0, 0, 6, 6),
            Child = row
        };
    }

    private void ShellWindow_DragOver(object sender, System.Windows.DragEventArgs e)
    {
        e.Effects = e.Data.GetDataPresent(System.Windows.DataFormats.FileDrop)
            ? System.Windows.DragDropEffects.Copy
            : System.Windows.DragDropEffects.None;
        e.Handled = true;
    }

    private void ShellWindow_Drop(object sender, System.Windows.DragEventArgs e)
    {
        if (e.Data.GetData(System.Windows.DataFormats.FileDrop) is string[] files)
            AddDraftAttachments(files);
    }

    /// <summary>Ctrl+V with an image or copied files on the clipboard attaches them.</summary>
    private bool TryPasteAttachments()
    {
        try
        {
            if (Clipboard.ContainsFileDropList())
            {
                AddDraftAttachments(Clipboard.GetFileDropList().Cast<string>());
                return true;
            }
            if (Clipboard.ContainsImage() && Clipboard.GetImage() is { } image)
            {
                Directory.CreateDirectory(PastedFilesFolder);
                var path = Path.Combine(PastedFilesFolder, $"pasted_{DateTime.Now:yyyyMMdd_HHmmss_fff}.png");
                var encoder = new PngBitmapEncoder();
                encoder.Frames.Add(BitmapFrame.Create(image));
                using (var stream = File.Create(path))
                    encoder.Save(stream);
                AddDraftAttachments([path]);
                return true;
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Runtime.InteropServices.ExternalException)
        {
            SetStatus("Couldn't paste: " + ex.Message, StatusKind.Warning);
        }
        return false;
    }

    private void ImageMode_Click(object sender, RoutedEventArgs e) => SetImageMode(!_imageMode);

    private void SetImageMode(bool on)
    {
        if (on && _imageClient is null)
        {
            AddErrorMessage(_imageProblem ?? "Image creation isn't configured.", isError: false);
            ShowWelcome(false);
            on = false;
        }
        _imageMode = on;
        var brush = on ? Res("AccentBrush") : Res("TextSecondaryBrush");
        ImageModeIcon.Foreground = brush;
        ImageModeText.Foreground = brush;
        ImageModeText.Text = on ? "Creating image ✕" : "Create image";
        InputPlaceholder.Text = on
            ? (_draftAttachments.Any(AttachmentReader.IsImage) ? "Describe how to change the image" : "Describe an image")
            : (_current?.Temporary ?? _temporaryMode) ? "Message JARVIS (temporary)" : "Message JARVIS";
        MessageInput.Focus();
    }

    // ------------------------------------------------------------------
    // Sending attachments to the model
    // ------------------------------------------------------------------

    /// <summary>
    /// Text for every file attached in this chat (newest first), so follow-up
    /// questions can refer to earlier files too, like ChatGPT/Claude.
    /// </summary>
    private async Task<string?> BuildAttachmentContextAsync(ChatThread thread, string prompt, CancellationToken cancellationToken)
    {
        var paths = thread.Messages
            .Where(message => message.Attachments is { Count: > 0 })
            .SelectMany(message => message.Attachments!)
            .Reverse()
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();
        if (paths.Count == 0)
            return null;

        var builder = new StringBuilder();
        var budget = MaxAttachmentChars;
        for (var i = 0; i < paths.Count; i++)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var path = paths[i];
            var name = Path.GetFileName(path);
            if (paths.Count > 1)
                SetStatus($"Reading attachments ({i + 1}/{paths.Count})…", StatusKind.Busy);
            if (budget <= 0)
            {
                builder.Append("\n[").Append(paths.Count - i).Append(" older attachment(s) left out because of the size limit: ")
                    .Append(string.Join(", ", paths.Skip(i).Select(Path.GetFileName))).AppendLine("]");
                break;
            }
            string text;
            try
            {
                text = File.Exists(path)
                    ? await ReadAttachmentAsync(path, prompt, cancellationToken)
                    : "(This file was moved or deleted.)";
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                text = "(Couldn't read this file: " + ex.GetBaseException().Message + ")";
            }
            if (text.Length > budget)
                text = text[..budget] + "\n…(truncated — attachment size limit reached)";
            budget -= text.Length;
            builder.Append("=== ").Append(AttachmentReader.IsImage(path) ? "Image" : "File").Append(": ").Append(name)
                .Append(" (path: ").Append(path).AppendLine(") ===");
            builder.AppendLine(text.Trim());
            builder.AppendLine();
        }
        SetStatus("Thinking…", StatusKind.Busy);
        return builder.ToString();
    }

    private async Task<string> ReadAttachmentAsync(string path, string prompt, CancellationToken cancellationToken)
    {
        var key = path + "|" + File.GetLastWriteTimeUtc(path).Ticks;
        if (_attachmentTextCache.TryGetValue(key, out var cached))
            return cached;

        string text;
        if (AttachmentReader.IsImage(path))
        {
            var reader = _session?.ImageReader;
            if (reader is null)
                return "(An image is attached, but image reading is turned off. Set JARVIS_VISION_PROVIDER=gemini, or install the local Ollama vision model.)";
            var image = LoadImageForModel(path, 1600);
            text = "Description by the vision model:\n" + await reader.DescribeImagesAsync(
                "Describe this image thoroughly for someone who cannot see it. Transcribe all visible text, numbers, " +
                "tables, code and labels exactly. Describe charts, diagrams, people, objects and layout. " +
                "The user's current request, for context: " + (string.IsNullOrWhiteSpace(prompt) ? "(none)" : prompt),
                [image],
                cancellationToken);
        }
        else
        {
            text = await AttachmentReader.ReadTextAsync(path, cancellationToken);
        }
        _attachmentTextCache[key] = text;
        return text;
    }

    /// <summary>Loads an image, scaled down to <paramref name="maxSide"/> pixels, as JPEG/PNG bytes.</summary>
    private static AIImage LoadImageForModel(string path, int maxSide)
    {
        var frame = BitmapFrame.Create(new Uri(path), BitmapCreateOptions.IgnoreColorProfile, BitmapCacheOption.OnLoad);
        BitmapSource source = frame;
        var longest = Math.Max(frame.PixelWidth, frame.PixelHeight);
        if (longest > maxSide)
        {
            var scale = (double)maxSide / longest;
            source = new TransformedBitmap(frame, new ScaleTransform(scale, scale));
        }
        var png = Path.GetExtension(path).Equals(".png", StringComparison.OrdinalIgnoreCase);
        BitmapEncoder encoder = png ? new PngBitmapEncoder() : new JpegBitmapEncoder { QualityLevel = 88 };
        encoder.Frames.Add(BitmapFrame.Create(source));
        using var stream = new MemoryStream();
        encoder.Save(stream);
        return new AIImage(Path.GetFileName(path), png ? "image/png" : "image/jpeg", stream.ToArray());
    }

    // ------------------------------------------------------------------
    // Image creation
    // ------------------------------------------------------------------

    private async Task CreateImageReplyAsync(ChatThread thread, string prompt, IReadOnlyList<string> attachments, CancellationToken cancellationToken)
    {
        if (_imageClient is null)
        {
            HideThinking();
            AddErrorMessage(_imageProblem ?? "Image creation isn't configured.");
            SetStatus("Image creation not set up", StatusKind.Warning);
            return;
        }

        var inputs = attachments.Where(AttachmentReader.IsImage).Where(File.Exists)
            .Select(path => LoadImageForModel(path, 2048)).ToList();
        if (inputs.Count == 0 && ImageRequestDetector.LooksLikeImageEdit(prompt))
        {
            // "make it blue" edits the last picture JARVIS created in this chat.
            var last = thread.Messages.LastOrDefault(message => message.Role == "assistant" && message.Images is { Count: > 0 });
            var lastPath = last?.Images?.LastOrDefault(File.Exists);
            if (lastPath is not null)
                inputs.Add(LoadImageForModel(lastPath, 2048));
        }

        SetStatus($"Creating image with {_imageClient.ProviderName}…", StatusKind.Busy);
        var started = Stopwatch.StartNew();
        var result = await _imageClient.GenerateAsync(prompt, inputs, ImageRequestDetector.AspectRatioFor(prompt), cancellationToken);
        started.Stop();

        Directory.CreateDirectory(CreatedImagesFolder);
        var paths = new List<string>();
        for (var i = 0; i < result.Images.Count; i++)
        {
            var image = result.Images[i];
            var extension = image.MimeType switch { "image/jpeg" => "jpg", "image/webp" => "webp", _ => "png" };
            var path = Path.Combine(CreatedImagesFolder, $"JARVIS_{DateTime.Now:yyyyMMdd_HHmmss}_{i + 1}.{extension}");
            await File.WriteAllBytesAsync(path, image.Data, cancellationToken);
            paths.Add(path);
        }

        HideThinking();
        var model = $"{_imageClient.ProviderName} · {_imageClient.Model}";
        thread.Messages.Add(new ChatThreadMessage { Role = "assistant", Content = result.Text, Model = model, Images = paths });
        thread.UpdatedAt = DateTimeOffset.Now;
        await SaveThreadAsync(thread);
        if (ReferenceEquals(_current, thread))
            AddAssistantMessage(result.Text, model, started.Elapsed, isLast: true, animate: true, images: paths);
        SetStatus("Image saved to Pictures\\JARVIS", StatusKind.Ready);
    }

    private FrameworkElement CreateImageView(string path)
    {
        if (!File.Exists(path))
        {
            return new TextBlock
            {
                Text = "(Image was moved or deleted: " + Path.GetFileName(path) + ")",
                Foreground = Res("TextTertiaryBrush"),
                FontSize = 12.5,
                Margin = new Thickness(0, 6, 0, 0)
            };
        }

        var bitmap = LoadBitmap(path, 1024);
        var image = new System.Windows.Controls.Image
        {
            Source = bitmap,
            Stretch = Stretch.Uniform,
            MaxWidth = 480,
            MaxHeight = 560,
            HorizontalAlignment = HorizontalAlignment.Left,
            Cursor = Cursors.Hand,
            ToolTip = "Open full size"
        };
        image.SizeChanged += (_, e) =>
            image.Clip = new RectangleGeometry(new Rect(e.NewSize), 14, 14);
        image.MouseLeftButtonUp += (_, _) => OpenWithShell(path);

        var actions = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(-6, 4, 0, 0) };
        actions.Children.Add(ActionButton("", "Open full size", _ => OpenWithShell(path)));
        actions.Children.Add(ActionButton("", "Copy image", button =>
        {
            try
            {
                Clipboard.SetImage(LoadBitmap(path, 0));
                SetStatus("Image copied", StatusKind.Ready);
            }
            catch (Exception ex) when (ex is IOException or System.Runtime.InteropServices.ExternalException)
            {
                SetStatus("Couldn't copy the image", StatusKind.Warning);
            }
        }));
        actions.Children.Add(ActionButton("", "Show in folder", _ =>
            Process.Start(new ProcessStartInfo("explorer.exe", "/select,\"" + path + "\"") { UseShellExecute = true })));
        actions.Children.Add(ActionButton("", "Edit this image", _ =>
        {
            AddDraftAttachments([path]);
            SetImageMode(true);
        }));

        var panel = new StackPanel { Margin = new Thickness(0, 8, 0, 0) };
        panel.Children.Add(image);
        panel.Children.Add(actions);
        return panel;
    }

    private static BitmapImage LoadBitmap(string path, int decodeWidth)
    {
        var bitmap = new BitmapImage();
        bitmap.BeginInit();
        bitmap.CacheOption = BitmapCacheOption.OnLoad;
        bitmap.CreateOptions = BitmapCreateOptions.IgnoreColorProfile;
        bitmap.UriSource = new Uri(path);
        if (decodeWidth > 0)
            bitmap.DecodePixelWidth = decodeWidth;
        bitmap.EndInit();
        bitmap.Freeze();
        return bitmap;
    }

    /// <summary>Files mentioned in a reply that exist on disk (results of media_studio and other tools).</summary>
    private static (List<string> Images, List<string> Files) FindCreatedFiles(string reply)
    {
        var images = new List<string>();
        var files = new List<string>();
        foreach (System.Text.RegularExpressions.Match match in System.Text.RegularExpressions.Regex.Matches(reply,
                     @"[A-Za-z]:\\[^\r\n""<>|*?`]+?\.(png|jpe?g|webp|gif|bmp|tiff?|pdf|docx|xlsx|csv|pptx|txt|md|html|odt|rtf|mp4|webm|mov|mkv|mp3|m4a|wav|ogg)\b",
                     System.Text.RegularExpressions.RegexOptions.IgnoreCase))
        {
            var path = match.Value;
            if (!File.Exists(path) || images.Contains(path, StringComparer.OrdinalIgnoreCase) || files.Contains(path, StringComparer.OrdinalIgnoreCase))
                continue;
            if (File.GetLastWriteTime(path) < DateTime.Now.AddHours(-1))
                continue; // only show freshly created results
            (AttachmentReader.IsImage(path) ? images : files).Add(path);
        }
        return (images, files);
    }

    private void OpenWithShell(string path)
    {
        try
        {
            Process.Start(new ProcessStartInfo(path) { UseShellExecute = true });
        }
        catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or FileNotFoundException)
        {
            SetStatus("Couldn't open " + Path.GetFileName(path), StatusKind.Warning);
        }
    }
}
