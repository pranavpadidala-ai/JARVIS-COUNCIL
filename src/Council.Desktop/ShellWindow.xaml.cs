using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Threading;
using Council.App.Chat;
using Council.App.Voice;
using Council.Desktop.Automation;
using Council.Desktop.Chat;
using Brush = System.Windows.Media.Brush;
using Button = System.Windows.Controls.Button;
using Clipboard = System.Windows.Clipboard;
using ContextMenu = System.Windows.Controls.ContextMenu;
using Cursors = System.Windows.Input.Cursors;
using HorizontalAlignment = System.Windows.HorizontalAlignment;
using KeyEventArgs = System.Windows.Input.KeyEventArgs;
using MenuItem = System.Windows.Controls.MenuItem;
using MessageBox = System.Windows.MessageBox;
using Orientation = System.Windows.Controls.Orientation;
using RichTextBox = System.Windows.Controls.RichTextBox;
using TextBox = System.Windows.Controls.TextBox;

namespace Council.Desktop;

/// <summary>
/// The main JARVIS desktop experience: a ChatGPT / Claude style chat window
/// with a chat-history sidebar, a centered conversation column, Markdown
/// replies and a rounded composer. It hides to the system tray on close.
/// </summary>
public partial class ShellWindow : Window
{
    private const double CompactWidth = 940;

    private readonly ChatThreadStore _store = new();
    private readonly PersonalizationStore _personalizationStore = new();
    private Personalization _personalization = new();
    private bool _temporaryMode;
    private readonly TaskCompletionSource _sessionReady = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private List<ChatThread> _threads = [];
    private ChatThread? _current;
    private AssistantSession? _session;
    private bool _sending;
    private bool _speakReplies;
    private bool _sidebarOpen = true;
    private bool _userCollapsedSidebar;
    private bool _stickToBottom = true;
    private bool _allowClose;
    private bool _trayHintShown;
    private WindowsVoiceService? _voice;
    private CancellationTokenSource? _voiceCapture;
    private CancellationTokenSource? _turnCancellation;
    private DispatcherTimer? _phoneRefreshTimer;
    private FrameworkElement? _thinkingRow;
    private DispatcherTimer? _thinkingTimer;

    public ShellWindow()
    {
        InitializeComponent();
        Loaded += ShellWindow_Loaded;
        Closing += (_, e) =>
        {
            if (_allowClose)
                return;
            e.Cancel = true;
            Hide();
            if (!_trayHintShown)
            {
                _trayHintShown = true;
                (System.Windows.Application.Current as App)?.CommandCenter?.ShowTrayHint();
            }
        };
        Closed += async (_, _) =>
        {
            _phoneRefreshTimer?.Stop();
            _thinkingTimer?.Stop();
            _voiceCapture?.Cancel();
            _voice?.StopAll();
            _voice?.Dispose();
            _turnCancellation?.Cancel();
            if (_session is not null)
                await _session.DisposeAsync();
        };
        StateChanged += (_, _) => UpdateMaximizeState();
        SizeChanged += (_, _) => ApplyResponsiveLayout();
        PreviewKeyDown += ShellWindow_PreviewKeyDown;
        System.Windows.Application.Current.SessionEnding += (_, _) => _allowClose = true;
    }

    // ------------------------------------------------------------------
    // Public entry points (tray, Command Center, wake word, task queue)
    // ------------------------------------------------------------------

    public void ShowAndActivate()
    {
        Show();
        if (WindowState == WindowState.Minimized)
            WindowState = WindowState.Normal;
        Activate();
        MessageInput.Focus();
    }

    /// <summary>Opens the window and places <paramref name="prompt"/> in the composer for review.</summary>
    public void OpenWithPrompt(string? prompt, bool startNewChat = false)
    {
        ShowAndActivate();
        if (startNewChat && !_sending)
            StartNewChat();
        if (!string.IsNullOrEmpty(prompt))
        {
            MessageInput.Text = prompt;
            MessageInput.CaretIndex = MessageInput.Text.Length;
        }
        MessageInput.Focus();
    }

    /// <summary>Used by the Hey JARVIS listener: capture one spoken command and answer it aloud.</summary>
    public async Task RunWakeWordVoiceTurnAsync(CancellationToken cancellationToken)
    {
        ShowAndActivate();
        await _sessionReady.Task.WaitAsync(cancellationToken);
        SetSpeakReplies(true);
        await CaptureVoiceCommandAsync(cancellationToken);
    }

    public void CloseForExit()
    {
        _allowClose = true;
        Close();
    }

    // ------------------------------------------------------------------
    // Startup
    // ------------------------------------------------------------------

    private async void ShellWindow_Loaded(object sender, RoutedEventArgs e)
    {
        ApplyPersonalizationToUi();

        BuildSuggestions();
        ApplyResponsiveLayout();
        ShowWelcome(true);
        MessageInput.Focus();

        _personalization = await _personalizationStore.LoadAsync();
        ApplyPersonalizationToUi();
        UpdateTemporaryUi();
        InitializeImageCreation();
        await ReloadThreadsAsync();

        try
        {
            _session = await AssistantSession.CreateAsync(additionalTools: [new WindowsAccessibilityTool()]);
            _session.SetCustomInstructions(_personalization.ToInstructions());
            _session.StartNewConversation();
            SetStatus(_session.ProviderName, StatusKind.Ready);
            ModelPillText.Text = _session.ProviderName;
            // The phone app is independent; the optional laptop phone bridge only appears when configured.
            var phoneBridgeConfigured = !string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("JARVIS_BRIDGE_BIND"));
            PhoneInboxButton.Visibility = phoneBridgeConfigured ? Visibility.Visible : Visibility.Collapsed;
            if (phoneBridgeConfigured)
            {
                PhoneInboxButton.ToolTip = _session.PhoneBridgeStatus;
                await RefreshPhoneInboxCountAsync();
                _phoneRefreshTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
                _phoneRefreshTimer.Tick += async (_, _) => await RefreshPhoneInboxCountAsync();
                _phoneRefreshTimer.Start();
            }
            _sessionReady.TrySetResult();
        }
        catch (Exception ex)
        {
            SetStatus("Not connected", StatusKind.Error);
            ModelPillText.Text = "offline";
            ShowWelcome(false);
            AddErrorMessage("I couldn't start the assistant: " + ex.GetBaseException().Message +
                "\n\nCheck your provider settings (JARVIS_AI_PROVIDER, OLLAMA_MODEL or an API key) and restart JARVIS.");
            _sessionReady.TrySetException(ex);
        }
        UpdateSendButton();
    }

    private void BuildSuggestions()
    {
        (string Title, string Subtitle, string Prompt)[] suggestions =
        [
            ("Plan my day", "Turn my tasks into a focused schedule",
                "Help me plan my day. Ask me for my tasks and deadlines, then build a prioritised schedule."),
            ("Research a topic", "Search the web and summarise sources",
                "Research the latest developments on a topic I choose and summarise them with sources. Ask me for the topic first."),
            ("Analyze a document", "Read a PDF, Word or Excel file",
                "I want you to analyse a document in my workspace. List the documents you can see and ask me which one to open."),
            ("Check the markets", "NIFTY breadth, movers and news",
                "Give me a concise Indian market check: index levels, breadth, notable movers and key news. Clearly mark anything you could not verify.")
        ];

        SuggestionGrid.Children.Clear();
        foreach (var (title, subtitle, prompt) in suggestions)
        {
            var content = new StackPanel();
            content.Children.Add(new TextBlock
            {
                Text = title,
                FontSize = 14,
                FontWeight = FontWeights.SemiBold,
                Foreground = Res("TextPrimaryBrush")
            });
            content.Children.Add(new TextBlock
            {
                Text = subtitle,
                FontSize = 13,
                Margin = new Thickness(0, 4, 0, 0),
                Foreground = Res("TextSecondaryBrush"),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            var card = new Button { Style = (Style)FindResource("SuggestionCard"), Content = content };
            card.Click += async (_, _) =>
            {
                MessageInput.Text = prompt;
                await SendMessageAsync();
            };
            SuggestionGrid.Children.Add(card);
        }
    }

    // ------------------------------------------------------------------
    // Sidebar: chat history
    // ------------------------------------------------------------------

    private async Task ReloadThreadsAsync()
    {
        try
        {
            _threads = (await _store.ListAsync()).ToList();
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            _threads = [];
        }
        RenderThreadList();
    }

    private void RenderThreadList()
    {
        ThreadList.Children.Clear();
        var filter = SearchBox.Text.Trim();
        var threads = string.IsNullOrEmpty(filter)
            ? _threads
            : _threads.Where(thread =>
                thread.Title.Contains(filter, StringComparison.OrdinalIgnoreCase) ||
                thread.Messages.Any(message => message.Content.Contains(filter, StringComparison.OrdinalIgnoreCase)))
              .ToList();

        if (threads.Count == 0)
        {
            ThreadList.Children.Add(new TextBlock
            {
                Text = string.IsNullOrEmpty(filter) ? "Your chats will appear here." : "No chats match your search.",
                Margin = new Thickness(10, 12, 10, 0),
                FontSize = 12.5,
                Foreground = Res("TextTertiaryBrush"),
                TextWrapping = TextWrapping.Wrap
            });
            return;
        }

        string? lastGroup = null;
        foreach (var thread in threads)
        {
            var group = GroupFor(thread);
            if (group != lastGroup)
            {
                ThreadList.Children.Add(new TextBlock
                {
                    Text = group,
                    Margin = new Thickness(10, lastGroup is null ? 6 : 18, 0, 6),
                    FontSize = 12,
                    FontWeight = FontWeights.SemiBold,
                    Foreground = Res("TextTertiaryBrush")
                });
                lastGroup = group;
            }
            ThreadList.Children.Add(CreateThreadButton(thread));
        }
    }

    private static string GroupFor(ChatThread thread)
    {
        if (thread.Pinned)
            return "Pinned";
        var days = (DateTime.Today - thread.UpdatedAt.LocalDateTime.Date).TotalDays;
        return days switch
        {
            <= 0 => "Today",
            <= 1 => "Yesterday",
            <= 7 => "Previous 7 days",
            <= 30 => "Previous 30 days",
            _ => thread.UpdatedAt.LocalDateTime.ToString("MMMM yyyy")
        };
    }

    private Button CreateThreadButton(ChatThread thread)
    {
        var isCurrent = _current?.Id == thread.Id;
        var more = new Button
        {
            Style = (Style)FindResource("MessageActionButton"),
            Content = "",
            Width = 24,
            Height = 24,
            ToolTip = "Options",
            Opacity = isCurrent ? 1 : 0
        };
        DockPanel.SetDock(more, Dock.Right);

        var title = new TextBlock
        {
            Text = thread.Title,
            FontSize = 13.5,
            Foreground = Res("TextPrimaryBrush"),
            TextTrimming = TextTrimming.CharacterEllipsis,
            VerticalAlignment = VerticalAlignment.Center
        };
        var row = new DockPanel { LastChildFill = true };
        row.Children.Add(more);
        row.Children.Add(title);

        var button = new Button
        {
            Style = (Style)FindResource("ThreadItem"),
            Content = row,
            ToolTip = thread.Title,
            Background = isCurrent ? Res("SurfaceActiveBrush") : System.Windows.Media.Brushes.Transparent,
            Padding = new Thickness(10, 6, 6, 6)
        };
        button.MouseEnter += (_, _) => more.Opacity = 1;
        button.MouseLeave += (_, _) => more.Opacity = _current?.Id == thread.Id ? 1 : 0;
        button.Click += (_, _) => OpenThread(thread);

        var menu = CreateThreadMenu(thread);
        button.ContextMenu = menu;
        more.Click += (_, e) =>
        {
            e.Handled = true;
            menu.PlacementTarget = more;
            menu.Placement = PlacementMode.Bottom;
            menu.IsOpen = true;
        };
        return button;
    }

    private ContextMenu CreateThreadMenu(ChatThread thread)
    {
        var menu = new ContextMenu();
        menu.Items.Add(MenuItemFor(thread.Pinned ? "Unpin" : "Pin", async () =>
        {
            thread.Pinned = !thread.Pinned;
            await SaveThreadAsync(thread);
        }));
        menu.Items.Add(MenuItemFor("Rename", async () =>
        {
            var name = TextPromptDialog.Ask(this, "Rename chat", "Chat name", thread.Title);
            if (string.IsNullOrWhiteSpace(name))
                return;
            thread.Title = name.Trim().Length > 80 ? name.Trim()[..80] : name.Trim();
            await SaveThreadAsync(thread);
        }));
        menu.Items.Add(MenuItemFor("Export as Markdown…", () =>
        {
            ExportThread(thread);
            return Task.CompletedTask;
        }));
        var delete = MenuItemFor("Delete", async () => await DeleteThreadAsync(thread));
        delete.Foreground = Res("DangerBrush");
        menu.Items.Add(delete);
        return menu;
    }

    private static MenuItem MenuItemFor(string header, Func<Task> action)
    {
        var item = new MenuItem { Header = header };
        item.Click += async (_, _) => await action();
        return item;
    }

    private async Task DeleteThreadAsync(ChatThread thread)
    {
        var answer = MessageBox.Show(this,
            $"Delete \"{thread.Title}\"?\n\nThis removes the chat from this computer. Saved memories and learned practices are not affected.",
            "Delete chat", MessageBoxButton.OKCancel, MessageBoxImage.Warning);
        if (answer != MessageBoxResult.OK)
            return;
        await _store.DeleteAsync(thread.Id);
        _threads.RemoveAll(item => item.Id == thread.Id);
        if (_current?.Id == thread.Id)
            StartNewChat();
        RenderThreadList();
    }

    private async Task SaveThreadAsync(ChatThread thread)
    {
        if (thread.Temporary)
            return; // Temporary chats live only in this window.
        try
        {
            await _store.SaveAsync(thread);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or
                                   System.Security.Cryptography.CryptographicException)
        {
            SetStatus("Couldn't save chat: " + ex.Message, StatusKind.Warning);
        }
        if (!_threads.Contains(thread))
            _threads.Insert(0, thread);
        _threads = _threads
            .OrderByDescending(item => item.Pinned)
            .ThenByDescending(item => item.UpdatedAt)
            .ToList();
        RenderThreadList();
    }

    private void OpenThread(ChatThread thread)
    {
        if (_sending)
        {
            SetStatus("Wait for the current reply, or press Stop", StatusKind.Warning);
            return;
        }
        _current = thread;
        _temporaryMode = false;
        _session?.ResumeConversation(thread.ToAIMessages());
        Transcript.Children.Clear();
        ShowWelcome(thread.Messages.Count == 0);
        UpdateTemporaryUi();
        for (var i = 0; i < thread.Messages.Count; i++)
        {
            var message = thread.Messages[i];
            if (message.Role == "user")
                AddUserMessage(message.Content, message.Attachments);
            else
                AddAssistantMessage(message.Content, message.Model, null, isLast: i == thread.Messages.Count - 1,
                    images: message.Images, files: message.Attachments);
        }
        RenderThreadList();
        _stickToBottom = true;
        ScrollToEnd();
        if (ActualWidth < CompactWidth)
            SetSidebar(false);
        MessageInput.Focus();
    }

    private void StartNewChat()
    {
        if (_sending)
            return;
        _current = null;
        _session?.StartNewConversation();
        Transcript.Children.Clear();
        ShowWelcome(true);
        UpdateTemporaryUi();
        RenderThreadList();
        MessageInput.Focus();
    }

    // ------------------------------------------------------------------
    // Sending
    // ------------------------------------------------------------------

    private async Task SendMessageAsync(
        string? overridePrompt = null,
        bool isRegeneration = false,
        IReadOnlyList<string>? attachmentsOverride = null,
        bool forceImage = false)
    {
        var prompt = (overridePrompt ?? MessageInput.Text).Trim();
        // Composer attachments go with a typed message; edits keep the edited message's files.
        var attachments = attachmentsOverride?.ToList()
            ?? (overridePrompt is null && !isRegeneration ? _draftAttachments.ToList() : []);
        if (_sending || (string.IsNullOrWhiteSpace(prompt) && attachments.Count == 0))
            return;

        if (prompt.Equals("/image", StringComparison.OrdinalIgnoreCase))
        {
            MessageInput.Clear();
            SetImageMode(!_imageMode);
            return;
        }
        var explicitImage = forceImage || (!isRegeneration && (_imageMode || prompt.StartsWith("/image ", StringComparison.OrdinalIgnoreCase)));
        if (prompt.StartsWith("/image ", StringComparison.OrdinalIgnoreCase))
            prompt = prompt[7..].Trim();
        var wantsImage = prompt.Length > 0 &&
            (explicitImage || (!isRegeneration && _imageClient is not null && ImageRequestDetector.LooksLikeImageRequest(prompt)));

        if (_session is null)
        {
            if (_sessionReady.Task.IsFaulted)
            {
                AddErrorMessage("The assistant isn't connected. Fix the provider configuration and restart JARVIS.");
                return;
            }
            SetStatus("Still starting… please wait a moment", StatusKind.Warning);
            return;
        }

        if (overridePrompt is null)
        {
            MessageInput.Clear();
            _draftAttachments.Clear();
            RenderAttachmentChips();
        }

        var thread = _current;
        if (thread is null)
        {
            var titleSource = prompt.Length > 0 ? prompt : Path.GetFileName(attachments[0]);
            thread = new ChatThread { Title = ChatThreadStore.SuggestTitle(titleSource), Temporary = _temporaryMode };
            _current = thread;
        }

        ShowWelcome(false);
        if (!isRegeneration)
        {
            AddUserMessage(prompt, attachments);
            thread.Messages.Add(new ChatThreadMessage
            {
                Role = "user",
                Content = prompt,
                Attachments = attachments.Count > 0 ? attachments : null,
                ImageRequest = wantsImage
            });
        }
        thread.UpdatedAt = DateTimeOffset.Now;
        await SaveThreadAsync(thread);

        _sending = true;
        UpdateSendButton();
        RemoveRegenerateButtons();
        ShowThinking(wantsImage ? "Creating image" : "Thinking");
        _stickToBottom = true;
        ScrollToEnd();

        using var turnCancellation = new CancellationTokenSource();
        _turnCancellation = turnCancellation;
        SetStatus(wantsImage ? "Creating image…" : "Thinking…", StatusKind.Busy);
        try
        {
            if (wantsImage)
            {
                await CreateImageReplyAsync(thread, prompt, attachments, turnCancellation.Token);
                return;
            }
            var attachmentContext = await BuildAttachmentContextAsync(thread, prompt, turnCancellation.Token);
            var question = prompt.Length > 0
                ? prompt
                : "Please look at the attached file(s) and tell me what they contain.";
            var response = await _session.SendAsync(question, attachmentContext, turnCancellation.Token);
            HideThinking();

            // The user may have switched chats while waiting; keep the reply with its thread.
            var model = string.Equals(response.Provider, response.Model, StringComparison.OrdinalIgnoreCase)
                ? response.Model
                : $"{response.Provider} · {response.Model}";
            var (createdImages, createdFiles) = FindCreatedFiles(response.Content);
            thread.Messages.Add(new ChatThreadMessage
            {
                Role = "assistant",
                Content = response.Content,
                Model = model,
                Images = createdImages.Count > 0 ? createdImages : null,
                Attachments = createdFiles.Count > 0 ? createdFiles : null
            });
            thread.UpdatedAt = DateTimeOffset.Now;
            await SaveThreadAsync(thread);

            if (ReferenceEquals(_current, thread))
                AddAssistantMessage(response.Content, model, response.Duration, isLast: true, animate: true, images: createdImages, files: createdFiles);
            SetStatus(_session.ProviderName, StatusKind.Ready);

            if (_speakReplies)
                await SpeakAsync(response.Content);
        }
        catch (OperationCanceledException) when (turnCancellation.IsCancellationRequested)
        {
            HideThinking();
            AddErrorMessage("Stopped. Anything already completed before you pressed Stop remains completed.", isError: false);
            SetStatus("Request cancelled", StatusKind.Ready);
        }
        catch (Exception ex)
        {
            HideThinking();
            AddErrorMessage("I couldn't complete that request: " + ex.GetBaseException().Message);
            SetStatus("Provider error", StatusKind.Error);
        }
        finally
        {
            if (ReferenceEquals(_turnCancellation, turnCancellation))
                _turnCancellation = null;
            _sending = false;
            UpdateSendButton();
            MessageInput.Focus();
        }
    }

    private async Task RegenerateAsync()
    {
        var thread = _current;
        if (_sending || thread is null || _session is null)
            return;

        var lastUser = thread.Messages.FindLastIndex(message => message.Role == "user");
        if (lastUser < 0)
            return;
        var prompt = thread.Messages[lastUser].Content;
        var wasImage = thread.Messages[lastUser].ImageRequest;

        // Drop the previous answer(s) to the last prompt and rebuild the context without that turn.
        thread.Messages.RemoveRange(lastUser + 1, thread.Messages.Count - lastUser - 1);
        _session.ResumeConversation(thread.Messages.Take(lastUser).Select(message =>
            new Council.Core.Models.AIMessage(message.Role, message.Content)));

        // Remove trailing assistant rows from the transcript.
        while (Transcript.Children.Count > 0 &&
               Transcript.Children[^1] is FrameworkElement { Tag: "assistant" or "error" })
            Transcript.Children.RemoveAt(Transcript.Children.Count - 1);

        await SendMessageAsync(prompt, isRegeneration: true,
            attachmentsOverride: wasImage ? thread.Messages[lastUser].Attachments : null, forceImage: wasImage);
    }

    private void Stop()
    {
        _voiceCapture?.Cancel();
        _turnCancellation?.Cancel();
        _voice?.StopAll();
    }

    // ------------------------------------------------------------------
    // Transcript rendering
    // ------------------------------------------------------------------

    private void AddUserMessage(string content, IReadOnlyList<string>? attachments = null)
    {
        var text = new TextBox
        {
            Style = (Style)FindResource("BareTextBox"),
            Text = content,
            IsReadOnly = true,
            TextWrapping = TextWrapping.Wrap,
            FontSize = 15,
            Cursor = Cursors.IBeam
        };
        var bubble = new Border
        {
            Background = Res("UserBubbleBrush"),
            CornerRadius = new CornerRadius(20),
            Padding = new Thickness(18, 10, 18, 10),
            HorizontalAlignment = HorizontalAlignment.Right,
            MaxWidth = 560,
            Child = text
        };

        var actions = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right,
            Margin = new Thickness(0, 4, 0, 0),
            Opacity = 0
        };
        actions.Children.Add(ActionButton("", "Copy", button => CopyToClipboard(content, button)));
        var row = new StackPanel { Margin = new Thickness(0, 8, 0, 14), Tag = "user", Background = System.Windows.Media.Brushes.Transparent };
        actions.Children.Add(ActionButton("", "Edit message", _ => BeginEditMessage(row, bubble, actions, content)));
        if (attachments is { Count: > 0 })
        {
            var files = new WrapPanel { HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 0, 0, 4), MaxWidth = 620 };
            foreach (var path in attachments)
                files.Children.Add(CreateAttachmentChip(path, onRemove: null));
            row.Children.Add(files);
        }
        if (!string.IsNullOrWhiteSpace(content))
            row.Children.Add(bubble);
        row.Children.Add(actions);
        row.MouseEnter += (_, _) => actions.Opacity = 1;
        row.MouseLeave += (_, _) => actions.Opacity = 0;
        Transcript.Children.Add(row);
        ScrollToEnd();
    }

    private void AddAssistantMessage(string content, string? model, TimeSpan? duration, bool isLast, bool animate = false,
        IReadOnlyList<string>? images = null, IReadOnlyList<string>? files = null)
    {
        var body = new RichTextBox
        {
            IsReadOnly = true,
            IsDocumentEnabled = true,
            BorderThickness = new Thickness(0),
            Background = System.Windows.Media.Brushes.Transparent,
            Foreground = Res("TextPrimaryBrush"),
            Padding = new Thickness(0),
            Margin = new Thickness(-5, 0, 0, 0), // RichTextBox has an internal 5px page inset
            SelectionBrush = Res("AccentBrush"),
            CaretBrush = System.Windows.Media.Brushes.Transparent,
            Document = MarkdownRenderer.Render(content),
            FocusVisualStyle = null
        };

        var actions = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(-6, 6, 0, 0) };
        actions.Children.Add(ActionButton("", "Copy", button => CopyToClipboard(content, button)));
        actions.Children.Add(ActionButton("", "Read aloud", async _ => await SpeakAsync(content)));
        if (isLast)
        {
            var regenerate = ActionButton("", "Regenerate", async _ => await RegenerateAsync());
            regenerate.Tag = "regenerate";
            actions.Children.Add(regenerate);
        }
        var meta = string.Join("  ·  ", new[]
        {
            model,
            duration is { } d && d > TimeSpan.Zero ? (d.TotalSeconds < 10 ? $"{d.TotalSeconds:0.0}s" : $"{d.TotalSeconds:0}s") : null
        }.Where(part => !string.IsNullOrWhiteSpace(part)));
        if (!string.IsNullOrEmpty(meta))
        {
            actions.Children.Add(new TextBlock
            {
                Text = meta,
                Margin = new Thickness(8, 0, 0, 0),
                FontSize = 11.5,
                Foreground = Res("TextTertiaryBrush"),
                VerticalAlignment = VerticalAlignment.Center
            });
        }

        var column = new StackPanel();
        if (!string.IsNullOrWhiteSpace(content))
            column.Children.Add(body);
        foreach (var image in images ?? [])
            column.Children.Add(CreateImageView(image));
        if (files is { Count: > 0 })
        {
            var chips = new WrapPanel { Margin = new Thickness(0, 8, 0, 0) };
            foreach (var file in files)
                chips.Children.Add(CreateAttachmentChip(file, onRemove: null));
            column.Children.Add(chips);
        }
        column.Children.Add(actions);

        var row = CreateAssistantRow(column, "assistant");
        Transcript.Children.Add(row);
        if (animate)
        {
            row.Opacity = 0;
            row.BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(220)));
        }
        ScrollToEnd();
    }

    private void AddErrorMessage(string content, bool isError = true)
    {
        var text = new TextBlock
        {
            Text = content,
            TextWrapping = TextWrapping.Wrap,
            FontSize = 14.5,
            Foreground = isError ? Res("DangerBrush") : Res("TextSecondaryBrush")
        };
        var box = new Border
        {
            Child = text,
            Padding = new Thickness(14, 10, 14, 10),
            CornerRadius = new CornerRadius(12),
            BorderThickness = new Thickness(1),
            BorderBrush = isError ? new SolidColorBrush(System.Windows.Media.Color.FromArgb(0x66, 0xF8, 0x71, 0x71)) : Res("BorderSubtleBrush"),
            Background = isError ? new SolidColorBrush(System.Windows.Media.Color.FromArgb(0x1A, 0xF8, 0x71, 0x71)) : System.Windows.Media.Brushes.Transparent,
            HorizontalAlignment = HorizontalAlignment.Left
        };
        Transcript.Children.Add(CreateAssistantRow(box, "error"));
        ScrollToEnd();
    }

    private Grid CreateAssistantRow(UIElement content, string tag)
    {
        var row = new Grid { Margin = new Thickness(0, 8, 0, 18), Tag = tag };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.Children.Add(CreateAvatar());
        Grid.SetColumn(content, 1);
        row.Children.Add(content);
        return row;
    }

    private FrameworkElement CreateAvatar() => new Border
    {
        Width = 28,
        Height = 28,
        CornerRadius = new CornerRadius(14),
        Background = Res("AvatarBrush"),
        VerticalAlignment = VerticalAlignment.Top,
        Margin = new Thickness(0, 0, 14, 0),
        Child = new TextBlock
        {
            Text = "J",
            FontSize = 13,
            FontWeight = FontWeights.Bold,
            Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(0x0D, 0x0D, 0x0D)),
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center
        }
    };

    private Button ActionButton(string glyph, string tooltip, Action<Button> onClick)
    {
        var button = new Button
        {
            Style = (Style)FindResource("MessageActionButton"),
            Content = glyph,
            ToolTip = tooltip
        };
        button.Click += (_, _) => onClick(button);
        return button;
    }

    private void RemoveRegenerateButtons()
    {
        foreach (var row in Transcript.Children.OfType<Grid>())
        {
            if (row.Children.OfType<StackPanel>().FirstOrDefault() is { } column &&
                column.Children.OfType<StackPanel>().LastOrDefault() is { } actions)
            {
                foreach (var button in actions.Children.OfType<Button>().Where(b => Equals(b.Tag, "regenerate")).ToList())
                    actions.Children.Remove(button);
            }
        }
    }

    private void ShowThinking(string label = "Thinking")
    {
        HideThinking();
        var started = DateTime.Now;
        var dots = new TextBlock { FontSize = 14.5, Foreground = Res("TextSecondaryBrush"), Text = label };
        var pulse = new DoubleAnimation(0.45, 1, TimeSpan.FromMilliseconds(700))
        {
            AutoReverse = true,
            RepeatBehavior = RepeatBehavior.Forever
        };
        dots.BeginAnimation(OpacityProperty, pulse);
        var row = CreateAssistantRow(dots, "thinking");
        _thinkingRow = row;
        Transcript.Children.Add(row);

        var tick = 0;
        _thinkingTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(450) };
        _thinkingTimer.Tick += (_, _) =>
        {
            tick = (tick + 1) % 4;
            var seconds = (int)(DateTime.Now - started).TotalSeconds;
            dots.Text = label + new string('.', tick) + (seconds >= 3 ? $"   {seconds}s" : string.Empty);
        };
        _thinkingTimer.Start();
        ScrollToEnd();
    }

    private void HideThinking()
    {
        _thinkingTimer?.Stop();
        _thinkingTimer = null;
        if (_thinkingRow is not null)
            Transcript.Children.Remove(_thinkingRow);
        _thinkingRow = null;
    }

    private void ShowWelcome(bool show)
    {
        TemporaryChatButton.Visibility = show || _current?.Temporary == true ? Visibility.Visible : Visibility.Collapsed;
        TemporaryChatButton.IsEnabled = show;
        WelcomePanel.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        TranscriptScroll.Visibility = show ? Visibility.Collapsed : Visibility.Visible;
        if (show)
            ScrollToBottomButton.Visibility = Visibility.Collapsed;
    }

    private void ScrollToEnd()
    {
        if (_stickToBottom)
            Dispatcher.BeginInvoke(DispatcherPriority.Background, () => TranscriptScroll.ScrollToEnd());
    }

    private void TranscriptScroll_ScrollChanged(object sender, ScrollChangedEventArgs e)
    {
        var distance = TranscriptScroll.ExtentHeight - TranscriptScroll.VerticalOffset - TranscriptScroll.ViewportHeight;
        if (e.ExtentHeightChange == 0)
            _stickToBottom = distance < 40;
        ScrollToBottomButton.Visibility = distance > 200 && TranscriptScroll.Visibility == Visibility.Visible
            ? Visibility.Visible
            : Visibility.Collapsed;
    }

    private void Transcript_PreviewMouseWheel(object sender, MouseWheelEventArgs e)
    {
        // Messages are hosted in RichTextBox/TextBox controls that would otherwise swallow
        // the wheel; always scroll the conversation instead.
        e.Handled = true;
        TranscriptScroll.ScrollToVerticalOffset(TranscriptScroll.VerticalOffset - e.Delta / 2.0);
    }

    private void ScrollToBottom_Click(object sender, RoutedEventArgs e)
    {
        _stickToBottom = true;
        TranscriptScroll.ScrollToEnd();
    }

    // ------------------------------------------------------------------
    // Composer
    // ------------------------------------------------------------------

    private async void MessageInput_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.V && Keyboard.Modifiers == ModifierKeys.Control &&
            !Clipboard.ContainsText() && TryPasteAttachments())
        {
            e.Handled = true;
            return;
        }
        if (e.Key == Key.Enter && Keyboard.Modifiers == ModifierKeys.None)
        {
            e.Handled = true;
            await SendMessageAsync();
        }
        else if (e.Key == Key.Enter && Keyboard.Modifiers == ModifierKeys.Control)
        {
            e.Handled = true;
            await SendMessageAsync();
        }
        else if (e.Key == Key.Up && string.IsNullOrEmpty(MessageInput.Text) && _current is not null)
        {
            // Like ChatGPT: Up on an empty composer recalls your last prompt for editing.
            var last = _current.Messages.LastOrDefault(message => message.Role == "user");
            if (last is not null)
            {
                e.Handled = true;
                MessageInput.Text = last.Content;
                MessageInput.CaretIndex = last.Content.Length;
            }
        }
    }

    private void MessageInput_TextChanged(object sender, TextChangedEventArgs e)
    {
        InputPlaceholder.Visibility = string.IsNullOrEmpty(MessageInput.Text) ? Visibility.Visible : Visibility.Collapsed;
        UpdateSendButton();
    }

    private void UpdateSendButton()
    {
        if (_sending || _voiceCapture is not null)
        {
            SendButton.Content = ""; // Stop
            SendButton.ToolTip = "Stop (Esc)";
            SendButton.IsEnabled = true;
        }
        else
        {
            SendButton.Content = ""; // Up arrow
            SendButton.ToolTip = "Send (Enter)";
            SendButton.IsEnabled = (!string.IsNullOrWhiteSpace(MessageInput.Text) || _draftAttachments.Count > 0) && _session is not null;
        }
    }

    private async void Send_Click(object sender, RoutedEventArgs e)
    {
        if (_sending || _voiceCapture is not null)
        {
            Stop();
            return;
        }
        await SendMessageAsync();
    }

    private void Attach_Click(object sender, RoutedEventArgs e)
    {
        var dialog = new Microsoft.Win32.OpenFileDialog
        {
            Title = "Add files and images",
            Multiselect = true,
            Filter = "All supported|*.pdf;*.docx;*.xlsx;*.xlsm;*.pptx;*.txt;*.md;*.csv;*.json;*.xml;*.html;*.cs;*.py;*.js;*.ts;*.java;*.cpp;*.c;*.h;*.sql;*.log;*.yaml;*.yml;*.png;*.jpg;*.jpeg;*.gif;*.bmp;*.webp|Images|*.png;*.jpg;*.jpeg;*.gif;*.bmp;*.webp|All files|*.*"
        };
        if (dialog.ShowDialog(this) == true)
            AddDraftAttachments(dialog.FileNames);
    }

    private void Commands_Click(object sender, RoutedEventArgs e) => ShowCommandMenu((FrameworkElement)sender);

    private void Capabilities_Click(object sender, RoutedEventArgs e) => ShowCommandMenu((FrameworkElement)sender);

    private void ShowCommandMenu(FrameworkElement target)
    {
        (string Header, string Text, bool SendNow)[] commands =
        [
            ("Remember a fact…   /remember", "/remember ", false),
            ("Teach a practice…   /learn", "/learn <when this happens> => <do this>", false),
            ("Show my memories   /memories", "/memories", true),
            ("Show learned practices   /instincts", "/instincts", true),
            ("List skills   /skills", "/skills", true),
            ("List agents   /agents", "/agents", true),
            ("Help   /help", "/help", true)
        ];
        var customize = new MenuItem { Header = "Customize JARVIS…" };
        customize.Click += async (_, _) => await EditPersonalizationAsync();
        var menu = new ContextMenu { PlacementTarget = target, Placement = PlacementMode.Top };
        var createImage = new MenuItem { Header = _imageMode ? "Stop creating images" : "Create image…   /image" };
        createImage.Click += (_, _) => SetImageMode(!_imageMode);
        menu.Items.Add(createImage);
        menu.Items.Add(customize);
        menu.Items.Add(new Separator());
        foreach (var (header, text, sendNow) in commands)
        {
            menu.Items.Add(MenuItemFor(header, async () =>
            {
                if (sendNow)
                {
                    await SendMessageAsync(text);
                    return;
                }
                MessageInput.Text = text;
                MessageInput.Focus();
                if (text.Contains('<'))
                    MessageInput.Select(text.IndexOf('<'), text.IndexOf('>') - text.IndexOf('<') + 1);
                else
                    MessageInput.CaretIndex = text.Length;
            }));
        }
        menu.IsOpen = true;
    }

    // ------------------------------------------------------------------
    // Voice
    // ------------------------------------------------------------------

    private async void Voice_Click(object sender, RoutedEventArgs e) => await CaptureVoiceCommandAsync(CancellationToken.None);

    private async Task CaptureVoiceCommandAsync(CancellationToken externalToken)
    {
        if (_voiceCapture is not null)
        {
            _voiceCapture.Cancel();
            _voice?.StopAll();
            return;
        }
        if (_sending)
            return;
        if (!OperatingSystem.IsWindows())
        {
            SetStatus("Voice input requires Windows", StatusKind.Warning);
            return;
        }

        var capture = CancellationTokenSource.CreateLinkedTokenSource(externalToken);
        _voiceCapture = capture;
        VoiceButton.Foreground = Res("AccentBrush");
        VoiceButton.ToolTip = "Listening… click to stop";
        UpdateSendButton();
        SetStatus("Listening… speak now", StatusKind.Busy);
        try
        {
            _voice ??= new WindowsVoiceService();
            var recognized = await _voice.ListenOnceAsync(capture.Token);
            if (string.IsNullOrWhiteSpace(recognized))
            {
                SetStatus("No speech recognized", StatusKind.Warning);
                return;
            }
            ResetVoiceUi(capture);
            MessageInput.Text = recognized.Trim();
            await SendMessageAsync();
        }
        catch (OperationCanceledException)
        {
            SetStatus("Voice capture stopped", StatusKind.Ready);
        }
        catch (Exception ex)
        {
            SetStatus("Voice unavailable: " + ex.GetBaseException().Message, StatusKind.Warning);
        }
        finally
        {
            ResetVoiceUi(capture);
            capture.Dispose();
        }
    }

    private void ResetVoiceUi(CancellationTokenSource capture)
    {
        if (!ReferenceEquals(_voiceCapture, capture))
            return;
        _voiceCapture = null;
        VoiceButton.ClearValue(ForegroundProperty);
        VoiceButton.ToolTip = "Voice input";
        UpdateSendButton();
    }

    private async Task SpeakAsync(string content)
    {
        if (!OperatingSystem.IsWindows())
            return;
        try
        {
            _voice ??= new WindowsVoiceService();
            _voice.StopAll();
            await _voice.SpeakAsync(content);
        }
        catch (OperationCanceledException)
        {
            // Stopped by the user.
        }
        catch (Exception ex)
        {
            SetStatus("Speech unavailable: " + ex.GetBaseException().Message, StatusKind.Warning);
        }
    }

    private void SpeakToggle_Click(object sender, RoutedEventArgs e) => SetSpeakReplies(!_speakReplies);

    private void SetSpeakReplies(bool enabled)
    {
        _speakReplies = enabled;
        SpeakToggle.Content = enabled ? "" : "";
        SpeakToggle.ToolTip = enabled ? "Read replies aloud: on" : "Read replies aloud: off";
        if (enabled)
            SpeakToggle.Foreground = Res("AccentBrush");
        else
        {
            SpeakToggle.ClearValue(ForegroundProperty);
            _voice?.StopAll();
        }
    }

    // ------------------------------------------------------------------
    // Toolbar, sidebar & window chrome
    // ------------------------------------------------------------------

    private void NewChat_Click(object sender, RoutedEventArgs e) => StartNewChat();

    private void NewChat_Executed(object sender, ExecutedRoutedEventArgs e) => StartNewChat();

    private void Find_Executed(object sender, ExecutedRoutedEventArgs e)
    {
        SetSidebar(true);
        SearchBox.Focus();
        SearchBox.SelectAll();
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        SearchPlaceholder.Visibility = string.IsNullOrEmpty(SearchBox.Text) ? Visibility.Visible : Visibility.Collapsed;
        RenderThreadList();
    }

    private void ShellWindow_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.B && Keyboard.Modifiers == ModifierKeys.Control)
        {
            e.Handled = true;
            _userCollapsedSidebar = _sidebarOpen;
            SetSidebar(!_sidebarOpen);
        }
        else if (e.Key == Key.Escape && (_sending || _voiceCapture is not null))
        {
            e.Handled = true;
            Stop();
        }
    }

    private void ToggleSidebar_Click(object sender, RoutedEventArgs e)
    {
        _userCollapsedSidebar = _sidebarOpen;
        SetSidebar(!_sidebarOpen);
    }

    private void SetSidebar(bool open)
    {
        _sidebarOpen = open;
        SidebarColumn.Width = open ? new GridLength(268) : new GridLength(0);
        Sidebar.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
        OpenSidebarButton.Visibility = open ? Visibility.Collapsed : Visibility.Visible;
        CollapsedNewChatButton.Visibility = open ? Visibility.Collapsed : Visibility.Visible;
    }

    private void ApplyResponsiveLayout()
    {
        if (!IsLoaded)
            return;
        if (ActualWidth < CompactWidth && _sidebarOpen)
            SetSidebar(false);
        else if (ActualWidth >= CompactWidth && !_sidebarOpen && !_userCollapsedSidebar)
            SetSidebar(true);
        SuggestionGrid.Columns = ActualWidth < 700 ? 1 : 2;
    }

    private void ModelPill_Click(object sender, RoutedEventArgs e)
    {
        var menu = new ContextMenu { PlacementTarget = ModelPill, Placement = PlacementMode.Bottom };
        var provider = Environment.GetEnvironmentVariable("JARVIS_AI_PROVIDER");
        menu.Items.Add(new MenuItem { Header = "Provider:  " + (_session?.ProviderName ?? "not connected"), IsEnabled = false });
        menu.Items.Add(new MenuItem { Header = "Setting:  JARVIS_AI_PROVIDER=" + (string.IsNullOrWhiteSpace(provider) ? "(auto)" : provider), IsEnabled = false });
        menu.Items.Add(MenuItemFor("How do I change the model?", () =>
        {
            MessageBox.Show(this,
                "JARVIS reads its model from environment variables when it starts:\n\n" +
                "  Local (free, private):  JARVIS_AI_PROVIDER=ollama   OLLAMA_MODEL=qwen3.5:2b-q4_K_M\n" +
                "  Google Gemini:  JARVIS_AI_PROVIDER=gemini   GEMINI_API_KEY=…\n" +
                "  OpenAI:  JARVIS_AI_PROVIDER=openai   OPENAI_API_KEY=…\n\n" +
                "Set them with scripts\\Setup-JarvisDesktop.ps1 or in Windows environment variables, then exit JARVIS from the tray and start it again.",
                "Model settings", MessageBoxButton.OK, MessageBoxImage.Information);
            return Task.CompletedTask;
        }));
        menu.IsOpen = true;
    }

    private void ThreadMenu_Click(object sender, RoutedEventArgs e)
    {
        if (_current is null || (!_threads.Contains(_current) && !_current.Temporary))
        {
            var menu = new ContextMenu { PlacementTarget = ThreadMenuButton, Placement = PlacementMode.Bottom };
            menu.Items.Add(new MenuItem { Header = "Start chatting to see options", IsEnabled = false });
            menu.IsOpen = true;
            return;
        }
        var threadMenu = _current.Temporary ? CreateTemporaryThreadMenu(_current) : CreateThreadMenu(_current);
        threadMenu.PlacementTarget = ThreadMenuButton;
        threadMenu.Placement = PlacementMode.Bottom;
        threadMenu.IsOpen = true;
    }

    private void CommandCenter_Click(object sender, RoutedEventArgs e) =>
        (System.Windows.Application.Current as App)?.CommandCenter?.RestoreFromTray();

    private void Tasks_Click(object sender, RoutedEventArgs e)
    {
        var tasks = new DevelopmentTasksWindow { Owner = this };
        tasks.Show();
    }

    private async void PhoneInbox_Click(object sender, RoutedEventArgs e)
    {
        if (_session is null)
            return;
        var window = new PhoneInboxWindow(_session) { Owner = this };
        window.ShowDialog();
        // Approved phone requests run in the active context; restore the visible chat's context afterwards.
        if (_current is not null)
            _session.ResumeConversation(_current.ToAIMessages());
        else
            _session.StartNewConversation();
        await RefreshPhoneInboxCountAsync();
    }

    private async Task RefreshPhoneInboxCountAsync()
    {
        if (_session is null)
            return;
        try
        {
            var commands = await _session.ListPhoneCommandsAsync();
            var pending = commands.Count(command => command.Status == Council.App.Phone.PhoneCommandStatus.Queued);
            PhoneBadge.Visibility = pending > 0 ? Visibility.Visible : Visibility.Collapsed;
            PhoneBadgeText.Text = pending.ToString();
            PhoneInboxButton.ToolTip = _session.PhoneBridgeStatus;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            PhoneInboxButton.ToolTip = "Phone inbox unavailable: " + ex.Message;
        }
    }

    // ------------------------------------------------------------------
    // Personalization, temporary chats, export, edit & resend
    // ------------------------------------------------------------------

    private void ApplyPersonalizationToUi()
    {
        var name = !string.IsNullOrWhiteSpace(_personalization.Name)
            ? _personalization.Name.Trim()
            : Environment.UserName;
        var greeting = DateTime.Now.Hour switch
        {
            < 5 => "Working late?",
            < 12 => "Good morning",
            < 17 => "Good afternoon",
            _ => "Good evening"
        };
        if (!string.IsNullOrWhiteSpace(name))
        {
            UserNameText.Text = name;
            UserInitial.Text = name[..1].ToUpperInvariant();
            greeting += ", " + char.ToUpperInvariant(name[0]) + name[1..];
        }
        GreetingText.Text = greeting;
    }

    private void ProfileCard_Click(object sender, MouseButtonEventArgs e) => _ = EditPersonalizationAsync();

    private async Task EditPersonalizationAsync()
    {
        var updated = PersonalizationDialog.Edit(this, _personalization);
        if (updated is null)
            return;
        try
        {
            await _personalizationStore.SaveAsync(updated);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or
                                   System.Security.Cryptography.CryptographicException)
        {
            SetStatus("Couldn't save personalization: " + ex.Message, StatusKind.Warning);
        }
        _personalization = updated;
        _session?.SetCustomInstructions(_personalization.ToInstructions());
        ApplyPersonalizationToUi();
        SetStatus(_personalization.IsEmpty ? "Custom instructions cleared" : "Custom instructions saved", StatusKind.Ready);
    }

    private void TemporaryChat_Click(object sender, RoutedEventArgs e)
    {
        if (_sending || (_current is not null && _current.Messages.Count > 0))
            return;
        _temporaryMode = !_temporaryMode;
        UpdateTemporaryUi();
    }

    private void UpdateTemporaryUi()
    {
        var temporary = _current?.Temporary ?? _temporaryMode;
        TemporaryChatButton.ToolTip = temporary
            ? "Temporary chat: on — this chat won't be saved to history"
            : "Temporary chat: off";
        TemporaryChatButton.Foreground = temporary ? Res("AccentBrush") : Res("TextSecondaryBrush");
        WelcomeSubtitle.Text = temporary
            ? "Temporary chat — it won't appear in your history and is forgotten when you leave it."
            : "How can I help you today?";
        InputPlaceholder.Text = temporary ? "Message JARVIS (temporary)" : "Message JARVIS";
    }

    private ContextMenu CreateTemporaryThreadMenu(ChatThread thread)
    {
        var menu = new ContextMenu();
        menu.Items.Add(MenuItemFor("Save to history", async () =>
        {
            thread.Temporary = false;
            _temporaryMode = false;
            await SaveThreadAsync(thread);
            UpdateTemporaryUi();
            SetStatus("Chat saved to history", StatusKind.Ready);
        }));
        menu.Items.Add(MenuItemFor("Export as Markdown…", () =>
        {
            ExportThread(thread);
            return Task.CompletedTask;
        }));
        return menu;
    }

    private void ExportThread(ChatThread thread)
    {
        if (thread.Messages.Count == 0)
            return;
        var safeName = new string(thread.Title.Select(c => Path.GetInvalidFileNameChars().Contains(c) ? '_' : c).ToArray()).Trim();
        var dialog = new Microsoft.Win32.SaveFileDialog
        {
            Title = "Export chat",
            FileName = (string.IsNullOrWhiteSpace(safeName) ? "JARVIS chat" : safeName) + ".md",
            DefaultExt = ".md",
            Filter = "Markdown (*.md)|*.md|Text (*.txt)|*.txt",
            OverwritePrompt = true
        };
        if (dialog.ShowDialog(this) != true)
            return;
        try
        {
            File.WriteAllText(dialog.FileName, ChatThreadStore.ToMarkdown(thread));
            SetStatus("Exported to " + Path.GetFileName(dialog.FileName), StatusKind.Ready);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            SetStatus("Couldn't export: " + ex.Message, StatusKind.Warning);
        }
    }

    /// <summary>Turns a sent message into an inline editor, like ChatGPT/Claude "Edit".</summary>
    private void BeginEditMessage(StackPanel row, Border bubble, StackPanel actions, string content)
    {
        if (_sending)
        {
            SetStatus("Wait for the current reply, or press Stop", StatusKind.Warning);
            return;
        }
        var editor = new TextBox
        {
            Style = (Style)FindResource("BareTextBox"),
            Text = content,
            AcceptsReturn = true,
            TextWrapping = TextWrapping.Wrap,
            FontSize = 15,
            MinHeight = 48,
            MaxHeight = 260,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto
        };
        var cancel = new Button { Content = "Cancel", Style = (Style)FindResource("GhostButton"), Padding = new Thickness(14, 6, 14, 6) };
        var send = new Button { Content = "Send", Style = (Style)FindResource("GhostButton"), Padding = new Thickness(14, 6, 14, 6), Margin = new Thickness(8, 0, 0, 0) };
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 10, 0, 0) };
        buttons.Children.Add(cancel);
        buttons.Children.Add(send);
        var panel = new StackPanel();
        panel.Children.Add(editor);
        panel.Children.Add(buttons);
        var editBox = new Border
        {
            Background = Res("SurfaceBrush"),
            BorderBrush = Res("BorderStrongBrush"),
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(18),
            Padding = new Thickness(16, 12, 12, 10),
            Child = panel
        };

        var bubbleIndex = row.Children.IndexOf(bubble);
        row.Children.Remove(bubble);
        row.Children.Insert(bubbleIndex, editBox);
        actions.Visibility = Visibility.Collapsed;

        void Restore()
        {
            row.Children.Remove(editBox);
            row.Children.Insert(bubbleIndex, bubble);
            actions.Visibility = Visibility.Visible;
        }

        cancel.Click += (_, _) => Restore();
        send.Click += async (_, _) =>
        {
            var text = editor.Text.Trim();
            if (string.IsNullOrEmpty(text) || text == content.Trim())
            {
                Restore();
                return;
            }
            await ResendEditedAsync(row, text);
        };
        editor.PreviewKeyDown += async (_, e) =>
        {
            if (e.Key == Key.Escape)
            {
                Restore();
                e.Handled = true;
            }
            else if (e.Key == Key.Enter && Keyboard.Modifiers == ModifierKeys.None)
            {
                e.Handled = true;
                var text = editor.Text.Trim();
                if (string.IsNullOrEmpty(text) || text == content.Trim())
                    Restore();
                else
                    await ResendEditedAsync(row, text);
            }
        };
        editor.Loaded += (_, _) =>
        {
            editor.Focus();
            editor.CaretIndex = editor.Text.Length;
        };
    }

    /// <summary>Drops the edited message and everything after it, then sends the new text.</summary>
    private async Task ResendEditedAsync(StackPanel row, string newText)
    {
        var thread = _current;
        if (_sending || thread is null || _session is null)
            return;
        var rowIndex = Transcript.Children.IndexOf(row);
        if (rowIndex < 0)
            return;

        var userOrdinal = Transcript.Children.Cast<UIElement>()
            .Take(rowIndex)
            .Count(child => child is FrameworkElement { Tag: "user" });
        var messageIndex = -1;
        for (int i = 0, seen = 0; i < thread.Messages.Count; i++)
        {
            if (thread.Messages[i].Role != "user")
                continue;
            if (seen++ == userOrdinal)
            {
                messageIndex = i;
                break;
            }
        }
        if (messageIndex < 0)
            return;

        var keptAttachments = thread.Messages[messageIndex].Attachments ?? [];
        var wasImage = thread.Messages[messageIndex].ImageRequest;
        thread.Messages.RemoveRange(messageIndex, thread.Messages.Count - messageIndex);
        while (Transcript.Children.Count > rowIndex)
            Transcript.Children.RemoveAt(Transcript.Children.Count - 1);
        _session.ResumeConversation(thread.ToAIMessages());
        await SendMessageAsync(newText, attachmentsOverride: keptAttachments, forceImage: wasImage);
    }

    private void Minimize_Click(object sender, RoutedEventArgs e) => WindowState = WindowState.Minimized;

    private void Maximize_Click(object sender, RoutedEventArgs e) =>
        WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;

    private void Close_Click(object sender, RoutedEventArgs e) => Close();

    private void UpdateMaximizeState()
    {
        var maximized = WindowState == WindowState.Maximized;
        // A maximized borderless window overhangs the screen by the resize border; compensate.
        RootGrid.Margin = maximized ? new Thickness(7) : new Thickness(0);
        MaximizeButton.Content = maximized ? "" : "";
        MaximizeButton.ToolTip = maximized ? "Restore" : "Maximize";
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private enum StatusKind { Ready, Busy, Warning, Error }

    private void SetStatus(string text, StatusKind kind)
    {
        ProviderStatus.Text = text;
        ProviderStatus.ToolTip = text;
        StatusDot.Fill = kind switch
        {
            StatusKind.Ready => new SolidColorBrush(System.Windows.Media.Color.FromRgb(0x22, 0xC5, 0x5E)),
            StatusKind.Busy => Res("AccentBrush"),
            StatusKind.Warning => new SolidColorBrush(System.Windows.Media.Color.FromRgb(0xF5, 0xA5, 0x24)),
            _ => Res("DangerBrush")
        };
    }

    private async void CopyToClipboard(string text, Button source)
    {
        try
        {
            Clipboard.SetText(text);
            var original = source.Content;
            source.Content = ""; // Check mark
            await Task.Delay(1400);
            source.Content = original;
        }
        catch (System.Runtime.InteropServices.ExternalException)
        {
            SetStatus("Clipboard is busy; try again", StatusKind.Warning);
        }
    }

    private Brush Res(string key) => (Brush)FindResource(key);
}
