import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';

export interface SignedInUser {
  id: string;
  username: string;
  displayName: string;
  email: string;
}

interface AuthStatus {
  authenticated: boolean;
  user: SignedInUser | null;
  loginUrl: string;
  logoutUrl: string;
  logoutForm: { parameter: string; token: string } | null;
}

export interface GitHubUser {
  login: string;
  name: string | null;
  avatarUrl: string;
  htmlUrl: string;
}

/**
 * Who is signed in (`/auth/status`), and their GitHub face (`/api/github/user`): the
 * approver on the stage. Every page needs a signed-in user; the server sends a browser
 * without one to the issuer before the app loads.
 */
@Injectable({ providedIn: 'root' })
export class Session {
  private readonly http = inject(HttpClient);
  private readonly status = signal<AuthStatus | null>(null);

  readonly user = computed(() => this.status()?.user ?? null);
  readonly github = signal<GitHubUser | null>(null);
  readonly initials = computed(() => initialsOf(this.user()?.displayName ?? 'You'));

  async load(): Promise<void> {
    try {
      const status = await firstValueFrom(this.http.get<AuthStatus>('/auth/status'));
      this.status.set(status);
      if (!status.authenticated) {
        this.signIn(status.loginUrl);
        return;
      }
      this.http.get<GitHubUser>('/api/github/user').subscribe({
        next: (user) => this.github.set(user),
        error: () => this.github.set(null), // no GitHub credential: initials instead
      });
    } catch {
      // the orchestrator is down: pages show their own errors
    }
  }

  signIn(loginUrl = this.status()?.loginUrl ?? '/oauth2/authorization/sso'): void {
    window.location.assign(loginUrl);
  }

  /**
   * Signs out with a form post, so that the browser follows the redirects through the
   * issuer's sign-out and back.
   */
  signOut(): void {
    const status = this.status();
    if (!status?.logoutForm) {
      return;
    }
    const form = document.createElement('form');
    form.method = 'post';
    form.action = status.logoutUrl;
    const token = document.createElement('input');
    token.type = 'hidden';
    token.name = status.logoutForm.parameter;
    token.value = status.logoutForm.token;
    form.append(token);
    document.body.append(form);
    form.submit();
  }
}

export function initialsOf(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  if (parts.length === 0) {
    return 'YOU';
  }
  return (parts.length === 1 ? parts[0].slice(0, 2) : parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
}
