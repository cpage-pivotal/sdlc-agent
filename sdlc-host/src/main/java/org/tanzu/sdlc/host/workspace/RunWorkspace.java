package org.tanzu.sdlc.host.workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jgit.api.CreateBranchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.errors.RevisionSyntaxException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.Repo;

/**
 * One run's files on the volume: the clone the agent works in ({@link #repository()}),
 * the agent runtime's home and the deployer's build output. The host does every git call
 * itself, with JGit and the user's token, so the agent never holds a credential:
 * <ul>
 * <li>the coder's clone is on the run's branch, created from the base branch on the
 * first turn, or checked out from the remote after the host lost the clone; after every
 * turn the host commits what changed, as the user, and pushes the branch;</li>
 * <li>a reviewer's or the deployer's clone is a commit of that branch, detached.</li>
 * </ul>
 * Calls are serialized: two reviewers of one run share its clone.
 */
public final class RunWorkspace {

	/** The failure code of a clone or fetch that failed. */
	public static final String REPOSITORY_UNAVAILABLE = "repository_unavailable";

	/** The failure code of a push the remote refused. */
	public static final String PUSH_REJECTED = "push_rejected";

	private static final String ORIGIN = "origin";

	private final Path directory;

	private final GitRemotes remotes;

	public RunWorkspace(Path directory, GitRemotes remotes) {
		this.directory = directory;
		this.remotes = remotes;
	}

	/** The clone, which is the agent's workspace. */
	public Path repository() {
		return this.directory.resolve("repo");
	}

	/** Where the agent runtime keeps the files it reads at startup, created. */
	public Path runtimeHome() {
		return directory("home");
	}

	/** Where the deployer builds the artifact it serves, created. */
	public Path artifacts() {
		return directory("artifacts");
	}

	/** Whether the clone exists. */
	public boolean cloned() {
		return Files.isDirectory(repository().resolve(".git"));
	}

	/**
	 * Checks out the run's branch, cloning the repository first if needed. A branch
	 * already on the remote (pushed by an earlier turn, before the host lost the clone)
	 * is continued; otherwise it starts from the base branch.
	 */
	public synchronized void openBranch(Repo repo, String branch, GitAuth auth) {
		run("open the branch", () -> {
			if (!cloned()) {
				clone(repo, auth, false);
			}
			try (Git git = open()) {
				Repository repository = git.getRepository();
				if (branch.equals(repository.getBranch())) {
					return;
				}
				boolean local = repository.findRef("refs/heads/" + branch) != null;
				boolean remote = repository.findRef("refs/remotes/" + ORIGIN + "/" + branch) != null;
				var checkout = git.checkout().setName(branch);
				if (!local) {
					checkout.setCreateBranch(true)
						.setStartPoint(remote ? ORIGIN + "/" + branch : ORIGIN + "/" + repo.baseBranch())
						.setUpstreamMode(CreateBranchCommand.SetupUpstreamMode.NOTRACK);
				}
				checkout.call();
			}
		});
	}

	/**
	 * Checks out a commit, detached, cloning the repository first if needed and
	 * fetching if the commit isn't there yet. Anything left in the working tree is
	 * discarded.
	 */
	public synchronized void checkout(Repo repo, String sha, GitAuth auth) {
		run("check out " + sha, () -> {
			if (!cloned()) {
				clone(repo, auth, true);
			}
			try (Git git = open()) {
				Repository repository = git.getRepository();
				if (resolveCommit(repository, sha) == null) {
					git.fetch().setRemote(ORIGIN).setCredentialsProvider(auth.credentials()).call();
				}
				ObjectId commit = resolveCommit(repository, sha);
				if (commit == null) {
					throw new TaskFailedException(REPOSITORY_UNAVAILABLE,
							"Commit " + sha + " is not in " + repo.fullName() + ".");
				}
				if (commit.equals(repository.resolve("HEAD")) && git.status().call().isClean()) {
					// Another task of the run (the other reviewer) checked it out
					return;
				}
				git.reset().setMode(ResetCommand.ResetType.HARD).call();
				git.clean().setCleanDirectories(true).setForce(true).setIgnore(false).call();
				git.checkout().setName(commit.name()).setForced(true).call();
			}
		});
	}

	/**
	 * Commits what the turn changed, as the user, and pushes the run's branch.
	 * @param message the commit message, trailers included
	 * @param author the user, who is the commit's author and committer
	 * @return the branch's head, and the files it changes against the base branch
	 */
	public synchronized Commit commitAndPush(Repo repo, String branch, String message, PersonIdent author,
			GitAuth auth) {
		return call("commit and push", () -> {
			try (Git git = open()) {
				git.add().addFilepattern(".").call();
				git.add().addFilepattern(".").setUpdate(true).call();
				boolean changed = !git.status().call().isClean();
				if (changed) {
					git.commit()
						.setMessage(message)
						.setAuthor(author)
						.setCommitter(author)
						.setNoVerify(true)
						.setSign(false)
						.call();
				}
				Iterable<PushResult> results = git.push()
					.setRemote(ORIGIN)
					.setRefSpecs(new RefSpec("HEAD:refs/heads/" + branch))
					.setCredentialsProvider(auth.credentials())
					.call();
				for (PushResult result : results) {
					for (RemoteRefUpdate update : result.getRemoteUpdates()) {
						if (update.getStatus() != RemoteRefUpdate.Status.OK
								&& update.getStatus() != RemoteRefUpdate.Status.UP_TO_DATE) {
							throw new TaskFailedException(PUSH_REJECTED, "Pushing " + branch + " to "
									+ repo.fullName() + " was refused: " + update.getStatus() + ".");
						}
					}
				}
				Repository repository = git.getRepository();
				ObjectId head = repository.resolve("HEAD");
				return new Commit(head.name(), changedFiles(repository, repo.baseBranch(), head), changed);
			}
		});
	}

	/**
	 * The changes of the checked-out commit against the base branch, from where it left
	 * the base branch, as a unified diff of at most the given length.
	 */
	public synchronized String diff(String baseBranch, int maxLength) {
		return call("diff against " + baseBranch, () -> {
			try (Git git = open(); ObjectReader reader = git.getRepository().newObjectReader()) {
				Repository repository = git.getRepository();
				ObjectId head = repository.resolve("HEAD");
				RevCommit mergeBase = mergeBase(repository, baseBranch, head);
				if (mergeBase == null) {
					return "";
				}
				ByteArrayOutputStream out = new ByteArrayOutputStream();
				try (DiffFormatter formatter = new DiffFormatter(out); RevWalk walk = new RevWalk(repository)) {
					formatter.setRepository(repository);
					formatter.format(mergeBase.getTree(), walk.parseCommit(head).getTree());
				}
				String diff = out.toString(StandardCharsets.UTF_8);
				return (diff.length() <= maxLength) ? diff : diff.substring(0, maxLength)
						+ "\n[The diff goes on: read the changed files in the workspace.]\n";
			}
		});
	}

	/**
	 * The commit the clone has checked out.
	 */
	public synchronized String head() {
		return call("read HEAD", () -> {
			try (Git git = open()) {
				return git.getRepository().resolve("HEAD").name();
			}
		});
	}

	private void clone(Repo repo, GitAuth auth, boolean noCheckout) throws GitAPIException, IOException {
		String url = this.remotes.check(repo.cloneUrl());
		Files.createDirectories(this.directory);
		Git.cloneRepository()
			.setURI(url)
			.setDirectory(repository().toFile())
			.setBranch(repo.baseBranch())
			.setNoCheckout(noCheckout)
			.setCredentialsProvider(auth.credentials())
			.setFs(NoHooksFs.INSTANCE)
			.call()
			.close();
	}

	private Git open() throws IOException {
		Repository repository = new FileRepositoryBuilder().setWorkTree(repository().toFile())
			.setFS(NoHooksFs.INSTANCE)
			.setMustExist(true)
			.build();
		return Git.wrap(repository);
	}

	private static @Nullable ObjectId resolveCommit(Repository repository, String sha) throws IOException {
		try {
			return repository.resolve(sha + "^{commit}");
		}
		catch (MissingObjectException | IncorrectObjectTypeException | RevisionSyntaxException ex) {
			return null;
		}
	}

	/**
	 * The files the branch changes: from where it left the base branch to its head.
	 */
	private static List<String> changedFiles(Repository repository, String baseBranch, ObjectId head)
			throws IOException, GitAPIException {
		RevCommit mergeBase = mergeBase(repository, baseBranch, head);
		if (mergeBase == null) {
			return List.of();
		}
		try (RevWalk walk = new RevWalk(repository); ObjectReader reader = repository.newObjectReader()) {
			CanonicalTreeParser from = new CanonicalTreeParser(null, reader, walk.parseCommit(mergeBase).getTree());
			CanonicalTreeParser to = new CanonicalTreeParser(null, reader, walk.parseCommit(head).getTree());
			Set<String> files = new LinkedHashSet<>();
			try (Git git = Git.wrap(repository)) {
				for (DiffEntry entry : git.diff().setOldTree(from).setNewTree(to).call()) {
					files.add((entry.getChangeType() == DiffEntry.ChangeType.DELETE) ? entry.getOldPath()
							: entry.getNewPath());
				}
			}
			return new ArrayList<>(files);
		}
	}

	/**
	 * Where the head left the base branch, or null if the base branch isn't known.
	 */
	private static @Nullable RevCommit mergeBase(Repository repository, String baseBranch, ObjectId head)
			throws IOException {
		ObjectId base = repository.resolve("refs/remotes/" + ORIGIN + "/" + baseBranch);
		if (base == null) {
			return null;
		}
		try (RevWalk walk = new RevWalk(repository)) {
			walk.setRevFilter(RevFilter.MERGE_BASE);
			walk.markStart(walk.parseCommit(base));
			walk.markStart(walk.parseCommit(head));
			RevCommit found = walk.next();
			return (found != null) ? walk.parseCommit(found) : null;
		}
	}

	private Path directory(String name) {
		Path path = this.directory.resolve(name);
		try {
			return Files.createDirectories(path);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	private void run(String what, GitAction action) {
		call(what, () -> {
			action.call();
			return null;
		});
	}

	private <T> T call(String what, GitCall<T> call) {
		try {
			return call.call();
		}
		catch (TransportException ex) {
			throw new TaskFailedException(new FailureReason(REPOSITORY_UNAVAILABLE,
					"Could not " + what + ": the remote refused or could not be reached."), ex);
		}
		catch (GitAPIException | IOException ex) {
			throw new IllegalStateException("Could not " + what + " in " + this.directory, ex);
		}
	}

	@FunctionalInterface
	private interface GitCall<T> {

		T call() throws GitAPIException, IOException;

	}

	@FunctionalInterface
	private interface GitAction {

		void call() throws GitAPIException, IOException;

	}

	/**
	 * The run's branch after a turn.
	 *
	 * @param headSha the commit the branch points at
	 * @param files the files the branch changes against the base branch
	 * @param committed whether the turn changed anything
	 */
	public record Commit(String headSha, List<String> files, boolean committed) {

	}

}
