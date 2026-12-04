import { TestBed } from '@angular/core/testing';

import { Cast, VoiceLine } from './cast';
import { VoiceAlerts } from './voice-alerts';

describe('voice alerts', () => {
  const lines: VoiceLine[] = [1, 2, 3, 4].map((n) => ({ text: `line ${n}`, src: `agents/kirti/voice/all_clear-${n}.mp3` }));
  let voice: VoiceAlerts;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        { provide: Cast, useValue: { lines: () => lines, of: () => null } satisfies Partial<Cast> },
      ],
    });
    voice = TestBed.inject(VoiceAlerts);
  });

  afterEach(() => voice.reset());

  it('says every line of an alert before repeating one, never the same twice in a row', () => {
    const said: string[] = [];
    for (let seq = 1; seq <= 40; seq++) {
      voice.announce(seq, 'standards', 'all_clear');
      said.push(voice.spoken().get(seq)!.text);
    }
    for (let i = 0; i < said.length; i += 4) {
      expect(new Set(said.slice(i, i + 4)).size).toBe(4);
    }
    for (let i = 1; i < said.length; i++) {
      expect(said[i]).not.toBe(said[i - 1]);
    }
  });

  it('shows who speaks, and remembers being muted', () => {
    voice.announce(1, 'standards', 'all_clear');
    expect(voice.speaking()).toEqual(expect.objectContaining({ seq: 1, actor: 'standards', alert: 'all_clear' }));

    voice.toggleMute();
    expect(voice.muted()).toBe(true);
    expect(localStorage.getItem('sdlc.voice.muted')).toBe('true');
  });
});
