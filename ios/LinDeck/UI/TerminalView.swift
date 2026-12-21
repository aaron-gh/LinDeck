import SwiftUI

/// The Terminal screen: a root shell in the installation. Output lines, then a field for the command.
struct TerminalView: View {
    @EnvironmentObject private var session: SessionController
    @ObservedObject var terminal: Terminal
    @State private var command = ""
    @FocusState private var focused: Bool

    var body: some View {
        VStack(spacing: 0) {
            ScrollViewReader { proxy in
                List {
                    ForEach(Array(terminal.lines.enumerated()), id: \.offset) { i, line in
                        Text(line.isEmpty ? " " : line)
                            .font(.system(.body, design: .monospaced))
                            .id(i)
                    }
                    if !terminal.openLine.isEmpty {
                        Text(terminal.openLine)
                            .font(.system(.body, design: .monospaced))
                            .id(-1)
                    }
                }
                .listStyle(.plain)
                .onChange(of: terminal.lines.count) {
                    proxy.scrollTo(terminal.openLine.isEmpty ? terminal.lines.count - 1 : -1, anchor: .bottom)
                }
            }
            HStack {
                TextField("Command", text: $command)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.system(.body, design: .monospaced))
                    .focused($focused)
                    .submitLabel(.send)
                    .onSubmit {
                        terminal.send(command)
                        command = ""
                        focused = true
                    }
                    .disabled(!terminal.running)
                Button("Ctrl+C") { terminal.sendControl(3) }
                    .disabled(!terminal.running)
            }
            .padding()
        }
        .navigationTitle("Terminal")
        .toolbar {
            Menu("More") {
                Button("Ctrl+D") { terminal.sendControl(4) }
                Button("Clear") { terminal.clear() }
                Button("Start the Shell Again") { session.openTerminal() }
                    .disabled(terminal.running)
            }
        }
        .onAppear {
            session.openTerminal()
            focused = true
        }
    }
}

/// Type Text: text typed or dictated in iOS, sent to Linux as typed keys (keyinject.py's text records).
struct TypeTextView: View {
    @EnvironmentObject private var session: SessionController
    @State private var text = ""
    @FocusState private var focused: Bool

    var body: some View {
        Form {
            Section {
                TextField("Text", text: $text, axis: .vertical)
                    .focused($focused)
                    .lineLimit(3...10)
                Button("Send") {
                    session.keys.text(text)
                    text = ""
                }
                .disabled(text.isEmpty || !session.keys.connected)
                Button("Send with Enter") {
                    session.keys.text(text + "\n")
                    text = ""
                }
                .disabled(text.isEmpty || !session.keys.connected)
            } footer: {
                if !session.keys.connected { Text("Start Session first.") }
            }
        }
        .navigationTitle("Type Text")
        .onAppear { focused = true }
    }
}
