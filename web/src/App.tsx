/** Sprint 0 shell: the chat UI (conversation list, messages, composer) arrives in Sprint 3. */
export default function App() {
  return (
    <div className="flex min-h-svh flex-col">
      <header className="bg-accent px-4 py-3 text-white">
        <h1 className="text-lg font-semibold">
          Hdra <span lang="ar">· هضرة</span>
        </h1>
      </header>
      <main className="grid flex-1 place-items-center p-6">
        <p className="text-muted">No conversations yet.</p>
      </main>
    </div>
  )
}
